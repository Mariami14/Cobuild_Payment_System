package ge.natsilo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static ge.natsilo.Support.*;

@RestController
@RequestMapping(headers="X-Service-Token")
class Control {
    static final Set<String> OFFER_FIELDS=Set.of("id","code","sku","brand","name","merchantId","unitPrice","stock","shipping","deliveryDays","matchType","compatibility","checkedAt","catalogType","displayDescription","photoUrl");
    /** Display names. Internal identifiers stay A, B and C. */
    static final Map<String,String> NAMES=Map.of("A","ვოზარ","B","მოტორ ჰაბი","C","ავტო კოდი");
    static final Set<String> FREE_TEXT_FIELDS=Set.of("description","note");
    static final Map<String,String> AUDIT_TYPE=Map.of("CREATED","ORDER_CREATED","PAYMENT_PENDING","PAYMENT_STARTED","PAID","PAYMENT_SUCCEEDED",
            "FAILED","PAYMENT_FAILED","REFUNDED","REFUNDED","STOPPED","ORDER_STOPPED");
    private final int tokenTtl,maxChecks;
    private final Support s;
    private final String bank;
    private final byte[] signingKey;
    private ObjectNode state;
    private final Set<String> workers=java.util.concurrent.ConcurrentHashMap.newKeySet();
    Control(Support s){
        this.s=s;bank=s.paymentBase();
        signingKey=s.cfg("MANDATE_HMAC_SECRET","demo-local-mandate-secret-min-32-chars").getBytes(StandardCharsets.UTF_8);
        if(signingKey.length<32 || !s.cfg("PAYMENT_PROVIDER_MODE","MOCK_SANDBOX").equals("MOCK_SANDBOX"))
            throw new IllegalArgumentException("Use MOCK_SANDBOX and a mandate secret of at least 32 bytes");
        tokenTtl=Integer.parseInt(s.cfg("TOKEN_TTL_SECONDS","120"));
        maxChecks=Integer.parseInt(s.cfg("RECONCILE_MAX_CHECKS","6"));
        state=s.load();
        // After a restart every unfinished attempt is checked again from scratch.
        for(var o:orders())if(o.has("attempt"))((ObjectNode)o.path("attempt")).put("checks",0);
    }

    String merchant(String m){return s.cfg("MERCHANT_"+m+"_URL","http://127.0.0.1:"+(8081+m.charAt(0)-'A'));}
    private ObjectNode orders(){return state.withObjectProperty("orders");}
    private ObjectNode mandates(){return state.withObjectProperty("mandates");}
    private ObjectNode order(String id){
        var order=orders().path(id);
        if(!order.isObject())throw error(404,"NOT_FOUND");
        return (ObjectNode)order;
    }
    private JsonNode account(){return s.call("GET",bank+"/internal/account",null);}
    @GetMapping("/api/account")
    JsonNode account(@RequestHeader("X-Service-Token") String key){s.auth(key);return account();}

    @PostMapping("/api/plans/preview")
    JsonNode preview(@RequestHeader("X-Service-Token") String key,@RequestBody JsonNode body){s.auth(key);return preview(body,false);}
    private ObjectNode preview(JsonNode body,boolean check){
        var groups=new TreeMap<String,ObjectNode>();
        long total=0;
        var lines=body.path("lines");
        if(!lines.isArray() || lines.size()>100)throw error(400,"INVALID_PLAN");
        var seen=new HashSet<String>();
        for(var input:lines){
            String m=input.path("merchantId").asText(), offer=input.path("offerId").asText(), code=input.path("code").asText();
            int qty=input.path("quantity").asInt();long quoted=input.path("unitPrice").asLong();
            if(!m.matches("[ABC]") || !offer.matches("[A-C]-[1-9][0-9]*") || qty<1 || qty>100 || quoted<1 || quoted>1000000 || !seen.add(code))
                throw error(400,"INVALID_PLAN");
            JsonNode line=input;
            if(check){
                var current=s.call("POST",merchant(m)+"/internal/offers",s.obj("offerId",offer,"vin",body.path("vin").asText()));
                long price=current.path("unitPrice").asLong();
                if(price!=quoted) throw error(409,"PRICE_CHANGED");
                if(current.path("stock").asInt()<qty) throw error(409,"OUT_OF_STOCK");
                if("UNKNOWN".equals(current.path("compatibility").asText()) && !body.path("unknownConsent").asBoolean())
                    throw error(409,"UNKNOWN_CONSENT_REQUIRED");
                if("NO".equals(current.path("compatibility").asText()) || !code.equals(current.path("code").asText()))
                    throw error(409,"INCOMPATIBLE");
                if(body.hasNonNull("deadlineDays") && current.path("deliveryDays").asInt()>body.path("deadlineDays").asInt())
                    throw error(409,"DEADLINE_UNAVAILABLE");
                line=s.obj("merchantId",m,"offerId",offer,"code",code,"quantity",qty,"unitPrice",price,
                        "name",current.path("name").asText(),"shipping",current.path("shipping").asLong());
            }
            long shipping=line.path("shipping").asLong();
            if(shipping<0 || shipping>1000000)throw error(400,"INVALID_PLAN");
            var group=groups.computeIfAbsent(m, ignored->s.obj("merchantId",m,"merchantName",NAMES.getOrDefault(m,m),"shipping",shipping,"total",shipping));
            if(group.path("shipping").asLong()!=shipping)throw error(400,"INVALID_PLAN");
            group.withArray("lines").add(line);
            group.put("total",group.path("total").asLong()+quoted*qty);
        }
        for(var group:groups.values()) total+=group.path("total").asLong();
        long available=account().path("available").asLong();
        Long over=body.hasNonNull("budget")?Math.max(0,total-body.path("budget").asLong()):null;
        return s.obj("groups",groups.values(),"total",total,"available",available,"shortfall",Math.max(0,total-available),
                "overBudgetBy",over,"missing",body.path("missing").asInt());
    }
    private String sign(String value){
        try {
            var mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(signingKey,"HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        }catch(java.security.GeneralSecurityException impossible){throw new IllegalStateException(impossible);}
    }

    @PostMapping("/api/mandates")
    synchronized JsonNode confirm(@RequestHeader("X-Service-Token") String key,@RequestBody JsonNode body){
        s.auth(key);
        String correlation=body.path("correlationId").asText();
        try{return createMandate(body,correlation);}
        catch(ResponseStatusException failure){
            audit(correlation,"PLAN_REJECTED","code",String.valueOf(failure.getReason()));s.save(state);throw failure;
        }
    }
    private JsonNode createMandate(JsonNode body,String correlation){
        String idem=body.path("idempotencyKey").asText();
        if(!correlation.matches("[a-f0-9-]{36}") || idem.isBlank() || idem.length()>100)throw error(400,"INVALID_PLAN");
        if(mandates().has(correlation)) {
            var old=mandates().path(correlation);
            if(!idem.equals(old.path("idempotencyKey").asText()))throw error(409,"ALREADY_CONFIRMED");
            return snapshot(correlation);
        }
        audit(correlation,"PLAN_RECEIVED","amount",body.path("approvedTotal").asLong());
        var preview=preview(body,true);
        long total=preview.path("total").asLong();
        if(total!=body.path("approvedTotal").asLong())throw error(409,"PRICE_CHANGED");
        if(total<=0)throw error(409,"NO_SELECTION");
        if(preview.path("missing").asInt()>0 && (!body.path("allowPartial").asBoolean() || !body.path("partialConsent").asBoolean()))
            throw error(409,"PARTIAL_CONSENT_REQUIRED");
        if(preview.path("overBudgetBy").asLong()>0)throw error(409,"OVER_BUDGET");
        if(preview.path("shortfall").asLong()>0)throw error(409,"INSUFFICIENT_FUNDS");
        String expiry=Instant.now().plusSeconds(900).toString();
        // The limit is the budget when there is one, otherwise exactly the confirmed total.
        long limit=body.hasNonNull("budget")?body.path("budget").asLong():total;
        var terms=s.obj("correlationId",correlation,"total",total,"limit",limit,"currency","GEL","expiresAt",expiry,
                "deadlineDays",body.path("deadlineDays"),"nonce",id(),
                "taskId",body.path("taskId").asText(),"groups",preview.path("groups"));
        mandates().set(correlation,s.obj("terms",terms,"signature",sign(terms.toString()),"stopped",false,"idempotencyKey",idem,"missing",body.path("missing").asInt()));
        for(var group:preview.path("groups")){
            String merchant=group.path("merchantId").asText();
            String orderId=merchant+"-"+id();
            var order=s.obj("id",orderId,"taskId",body.path("taskId").asText(),"correlationId",correlation,
                    "merchantId",merchant,"total",group.path("total").asLong(),"shipping",group.path("shipping").asLong(),
                    "lines",group.path("lines"),"paymentStatus","CREATED","deliveryStatus","AWAITING_DELIVERY","lastCheckedAt",now());
            orders().set(orderId,order);event(order,"CREATED");
        }
        audit(correlation,"MANDATE_SIGNED","amount",total);
        audit(correlation,"MANDATE_APPROVED","amount",total);
        s.save(state);
        start(correlation);
        return snapshot(correlation);
    }

    private synchronized void audit(String correlation,String event,Object... details){
        var row=s.obj("correlationId",correlation,"type",event,"at",now());
        for(int i=0;i+1<details.length;i+=2)row.set((String)details[i],s.json.valueToTree(details[i+1]));
        state.withArray("audit").add(row);
    }
    /** Firewall (ingest): the only place where merchant answers are turned into typed offers. Free text never leaves this method. */
    @PostMapping("/api/firewall/ingest")
    synchronized JsonNode ingest(@RequestHeader("X-Service-Token") String key,@RequestBody JsonNode body){
        s.auth(key);
        String correlation=body.path("correlationId").asText(),merchant=body.path("merchantId").asText();
        if(!merchant.matches("[ABC]") || !body.path("payload").path("offers").isArray())throw error(400,"INVALID_RESPONSE");
        var typed=s.json.createArrayNode();
        var dropped=new LinkedHashSet<String>();
        for(var offer:body.path("payload").path("offers")){
            if(!offer.isObject()){dropped.add("UNEXPECTED_FIELD_REJECTED");continue;}
            boolean unknown=false;
            for(var names=offer.fieldNames();names.hasNext();){
                String field=names.next();
                if(FREE_TEXT_FIELDS.contains(field))dropped.add("UNTRUSTED_DESCRIPTION_DROPPED");
                else if(!OFFER_FIELDS.contains(field))unknown=true;
            }
            if(unknown){dropped.add("UNEXPECTED_FIELD_REJECTED");continue;}
            var clean=typedOffer(merchant,offer);
            if(clean==null)dropped.add("UNEXPECTED_FIELD_REJECTED");else typed.add(clean);
        }
        for(String type:dropped)audit(correlation,type,"merchantId",merchant);
        s.save(state);
        return s.obj("offers",typed,"events",dropped);
    }
    private static final java.util.regex.Pattern SAFE_LABEL=java.util.regex.Pattern.compile("[\\p{L}\\p{N} .,()/+&-]{0,100}");
    private ObjectNode typedOffer(String merchant,JsonNode offer){
        for(String field:List.of("unitPrice","stock","shipping","deliveryDays"))if(!offer.path(field).isIntegralNumber())return null;
        for(String field:List.of("id","code","sku","matchType","compatibility","merchantId"))if(!offer.path(field).isTextual())return null;
        String id=offer.path("id").asText(),code=offer.path("code").asText(),sku=offer.path("sku").asText();
        String match=offer.path("matchType").asText(),compat=offer.path("compatibility").asText();
        long price=offer.path("unitPrice").asLong(),shipping=offer.path("shipping").asLong();
        int stock=offer.path("stock").asInt(-1),days=offer.path("deliveryDays").asInt();
        if(!merchant.equals(offer.path("merchantId").asText()) || !id.matches(merchant+"-[0-9]+") || !code.matches("[A-Z0-9._/-]{1,40}") ||
                !sku.matches("[A-Z0-9._/-]{1,40}") || !match.matches("EXACT|SUBSTITUTE") || !compat.matches("YES|NO|UNKNOWN") ||
                price<1 || price>1000000 || shipping<0 || shipping>1000000 || stock<0 || days<0 || days>365)return null;
        String catalog=offer.path("catalogType").asText("UNKNOWN"),photo=offer.path("photoUrl").asText("");
        if(!catalog.matches("ORIGINAL|ANALOG|UNKNOWN") || !photo.matches("(/img/parts/[A-Za-z0-9._-]{1,80})?"))return null;
        var typed=s.obj("id",id,"merchantId",merchant,"code",code,"sku",sku,"matchType",match,"compatibility",compat,"unitPrice",price,
                "shipping",shipping,"stock",stock,"deliveryDays",days,"catalogType",catalog,"checkedAt",now());
        if(!photo.isBlank())typed.put("photoUrl",photo);
        for(String field:List.of("brand","name","displayDescription")){
            String value=offer.path(field).asText();
            typed.put(field,SAFE_LABEL.matcher(value).matches()?value:"");
        }
        return typed;
    }
    @PostMapping("/internal/audit")
    synchronized JsonNode externalAudit(@RequestHeader("X-Service-Token") String key,@RequestBody JsonNode body){
        s.auth(key);String type=body.path("type").asText();
        if(!type.matches("UNTRUSTED_DESCRIPTION_DROPPED|UNEXPECTED_FIELD_REJECTED"))throw error(400,"INVALID_EVENT");
        audit(body.path("correlationId").asText(),type);s.save(state);return s.obj("ok",true);
    }
    @GetMapping("/api/audit/{id}")
    synchronized JsonNode auditTrail(@RequestHeader("X-Service-Token") String key,@PathVariable String id){
        s.auth(key);var rows=s.json.createArrayNode();for(var row:state.path("audit")) if(id.equals(row.path("correlationId").asText()))rows.add(row);
        return rows;
    }
    private void event(ObjectNode order,String type){
        order.put("lastCheckedAt",now());order.withArray("events").add(s.obj("type",type,"at",now()));
        audit(order.path("correlationId").asText(),AUDIT_TYPE.getOrDefault(type,type),"merchantId",order.path("merchantId").asText(),
                "amount",order.path("total").asLong());
    }
    private synchronized void status(String id,String status){
        var order=order(id);
        if(!order.path("paymentStatus").asText().equals(status)){order.put("paymentStatus",status);event(order,status);}
        s.save(state);
    }

    private void start(String correlation){
        if(workers.add(correlation)) Thread.startVirtualThread(()->{
            try{process(correlation);}finally{workers.remove(correlation);}
        });
    }
    private synchronized JsonNode mandate(String id){return mandates().path(id).deepCopy();}
    private synchronized ObjectNode copyOrder(String id){return order(id).deepCopy();}
    private List<String> orderIds(String correlation){
        var list=new ArrayList<String>();synchronized(this){for(var order:orders()) if(correlation.equals(order.path("correlationId").asText()))list.add(order.path("id").asText());}
        return list;
    }
    private void process(String correlation){
        var mandate=mandate(correlation);
        var terms=mandate.path("terms");
        if(!java.security.MessageDigest.isEqual(sign(terms.toString()).getBytes(StandardCharsets.UTF_8),
                mandate.path("signature").asText().getBytes(StandardCharsets.UTF_8))){
            synchronized(this){audit(correlation,"MANDATE_REJECTED","code","SIGNATURE_MISMATCH");s.save(state);}
            for(String id:orderIds(correlation))if(copyOrder(id).path("paymentStatus").asText().equals("CREATED"))status(id,"FAILED");
            return;
        }
        Instant expiry=Instant.parse(terms.path("expiresAt").asText());
        var ids=orderIds(correlation);
        // Reserve every basket before issuing any payment attempt.
        boolean reserveFailed=false;
        for(String id:ids) {
            var o=copyOrder(id);
            if(!o.path("paymentStatus").asText().equals("CREATED"))continue;
            if(mandate(correlation).path("stopped").asBoolean() || Instant.now().isAfter(expiry)){reserveFailed=true;break;}
            try{
                s.call("POST",merchant(o.path("merchantId").asText())+"/internal/quotes",
                        s.obj("idempotencyKey",id,"correlationId",correlation,"lines",o.path("lines")));
            }catch(ResponseStatusException failure){reserveFailed=true;break;}
        }
        if(reserveFailed){
            for(String id:ids) if(copyOrder(id).path("paymentStatus").asText().equals("CREATED")){
                release(id); status(id,mandate(correlation).path("stopped").asBoolean()?"STOPPED":"FAILED");
            }
            return;
        }
        for(String id:ids) {
            var o=copyOrder(id);
            if(!o.path("paymentStatus").asText().equals("CREATED"))continue;
            if(mandate(correlation).path("stopped").asBoolean() || Instant.now().isAfter(expiry)){release(id);status(id,"STOPPED");continue;}
            Instant tokenExpiry=Instant.now().plusSeconds(tokenTtl);
            try{
                var token=s.call("POST",bank+"/internal/tokens",s.obj("merchantPaymentId",id,"merchantId",o.path("merchantId").asText(),
                        "total",o.path("total").asLong(),"correlationId",correlation,"expiresAt",tokenExpiry.toString()));
                String scoped=token.path("token").asText();
                synchronized(this){audit(correlation,"TOKEN_ISSUED","merchantId",o.path("merchantId").asText(),"amount",o.path("total").asLong());}
                if(!beginAttempt(id,correlation,scoped,tokenExpiry)){revoke(id);release(id);status(id,"STOPPED");continue;}
                // 1) The merchant receives the token and confirms (from its own database) that the goods are available.
                tokenStage(id,"SENT");
                s.call("POST",merchant(o.path("merchantId").asText())+"/internal/quotes/"+id+"/accept",s.obj("token",scoped),9,Map.of());
                tokenStage(id,"CONFIRMED");
                // 2) Only after that the merchant executes the payment at the bank with the same token.
                var result=s.call("POST",merchant(o.path("merchantId").asText())+"/internal/quotes/"+id+"/complete",s.obj("token",scoped),7,Map.of());
                apply(id,result);
            }catch(ResponseStatusException failure){
                if(failure.getStatusCode().value()>=500 && !copyOrder(id).path("token").asText().isBlank()){
                    // Timeout or lost connection after the attempt was recorded: never retry, only reconcile.
                    synchronized(this){var row=order(id);row.put("paymentStatus","PAYMENT_PENDING");
                        ((ObjectNode)row.path("attempt")).put("status","STATUS_UNKNOWN");event(row,"STATUS_UNKNOWN");s.save(state);}
                }else {
                    synchronized(this){audit(correlation,"PAYMENT_FAILED","merchantId",o.path("merchantId").asText(),"code",String.valueOf(failure.getReason()));s.save(state);}
                    revoke(id);release(id);status(id,"FAILED");
                }
            }
            try{Thread.sleep(350);}catch(InterruptedException e){Thread.currentThread().interrupt();return;}
        }
    }
    private synchronized void tokenStage(String id,String stage){
        var o=order(id);o.put("tokenStatus",stage);event(o,"TOKEN_"+stage);s.save(state);
    }
    /** PaymentAttempt is written (STARTED) before any call to the merchant. */
    private synchronized boolean beginAttempt(String id,String correlation,String token,Instant tokenExpiry){
        var o=order(id);o.put("token",token).put("tokenExpiresAt",tokenExpiry.toString());s.save(state);
        if(mandate(correlation).path("stopped").asBoolean())return false;
        o.set("attempt",s.obj("status","STARTED","startedAt",now(),"checks",0));
        o.put("paymentStatus","PAYMENT_PENDING");event(o,"PAYMENT_PENDING");s.save(state);return true;
    }
    private synchronized void attempt(String id,String status){
        var o=order(id);
        if(o.path("attempt").isObject())((ObjectNode)o.path("attempt")).put("status",status);
    }
    private void apply(String id,JsonNode result){apply(id,result,false);}
    private void apply(String id,JsonNode result,boolean reconciled){
        String before=copyOrder(id).path("paymentStatus").asText();
        switch(result.path("status").asText()){
            case "PAID"->{attempt(id,"SUCCEEDED");status(id,"PAID");}
            case "REFUNDED"->{attempt(id,"REFUNDED");status(id,"REFUNDED");}
            case "FAILED","EXPIRED"->{attempt(id,"FAILED");revoke(id);status(id,"FAILED");}
            case "REFUND_PENDING"->status(id,"REFUND_PENDING");
            default->{return;}
        }
        if(reconciled && before.equals("PAYMENT_PENDING"))
            synchronized(this){audit(copyOrder(id).path("correlationId").asText(),"RECONCILED","merchantId",copyOrder(id).path("merchantId").asText(),
                    "code",result.path("status").asText());s.save(state);}
    }
    private void revoke(String id){
        String token=copyOrder(id).path("token").asText();
        if(!token.isBlank()){
            try{s.call("POST",bank+"/internal/tokens/"+token+"/revoke",s.obj());}catch(ResponseStatusException ignored){}
            synchronized(this){var o=order(id);if(!o.path("tokenStatus").asText().equals("USED")){o.put("tokenStatus","REVOKED");s.save(state);}}
        }
    }
    private void release(String id){
        var o=copyOrder(id);
        try{s.call("POST",merchant(o.path("merchantId").asText())+"/internal/quotes/"+id+"/release",s.obj());}catch(ResponseStatusException ignored){}
    }

    @Scheduled(initialDelay=3000,fixedDelayString="${RECONCILE_INTERVAL_MS:3000}")
    void reconcile(){reconcile(false);}
    private void reconcile(boolean manual){
        List<ObjectNode> pending=new ArrayList<>();
        List<String> recover=new ArrayList<>();
        synchronized(this){
            for(var o:orders()){
                String status=o.path("paymentStatus").asText();
                if(status.equals("PAYMENT_PENDING") || status.equals("REFUND_PENDING")){
                    if(manual && o.path("attempt").isObject())((ObjectNode)o.path("attempt")).put("checks",0);
                    pending.add(o.deepCopy());
                }
                if(status.equals("CREATED"))recover.add(o.path("correlationId").asText());
            }
        }
        for(String correlation:new LinkedHashSet<>(recover))start(correlation);
        for(var o:pending){
            if(workers.contains(o.path("correlationId").asText()))continue;
            String id=o.path("id").asText();
            // Connectivity failures are retried a limited number of times; after that only a manual reconcile continues.
            if(o.path("attempt").path("checks").asInt()>=maxChecks)continue;
            try{apply(id,s.call("GET",merchant(o.path("merchantId").asText())+"/internal/quotes/"+id+"/payment-status",null),true);}
            catch(ResponseStatusException problem){
                int code=problem.getStatusCode().value();
                var expires=o.path("tokenExpiresAt").isTextual()?Instant.parse(o.path("tokenExpiresAt").asText()):Instant.EPOCH;
                if(o.path("paymentStatus").asText().equals("PAYMENT_PENDING") && code==404){
                    // The bank has no payment for this reference: safe to fail only after the token can no longer be used.
                    if(Instant.now().isAfter(expires)){attempt(id,"FAILED");revoke(id);release(id);status(id,"FAILED");}
                } else synchronized(this){
                    var row=order(id);
                    if(row.path("attempt").isObject()){var a=(ObjectNode)row.path("attempt");a.put("checks",a.path("checks").asInt()+1);s.save(state);}
                }
            }
        }
    }
    /** The merchants' own event logs, merged. Used by the notifications and by the merchant console in the UI. */
    @GetMapping("/api/notifications")
    JsonNode notifications(@RequestHeader("X-Service-Token") String key){
        s.auth(key);
        var futures=NAMES.keySet().stream().sorted().map(m->java.util.concurrent.CompletableFuture.supplyAsync(()->{
            try{return s.call("GET",merchant(m)+"/internal/events",null,2,Map.of());}catch(RuntimeException unavailable){return (JsonNode)null;}
        })).toList();
        var rows=new ArrayList<JsonNode>();
        for(var future:futures){
            var merchantEvents=future.join();
            if(merchantEvents==null)continue;
            for(var event:merchantEvents.path("events")){
                var row=((ObjectNode)event).deepCopy();
                row.put("merchantId",merchantEvents.path("merchantId").asText());row.put("merchantName",merchantEvents.path("name").asText());
                rows.add(row);
            }
        }
        rows.sort(Comparator.comparing((JsonNode n)->Instant.parse(n.path("at").asText())).thenComparingLong(n->n.path("seq").asLong()));
        return s.json.valueToTree(rows.subList(Math.max(0,rows.size()-80),rows.size()));
    }
    @PostMapping("/api/reconcile")
    JsonNode reconcile(@RequestHeader("X-Service-Token") String key){s.auth(key);reconcile(true);return s.obj("ok",true);}
    private ObjectNode visible(JsonNode order){var copy=(ObjectNode)order.deepCopy();copy.remove("token");copy.remove("tokenExpiresAt");
        copy.put("merchantName",NAMES.getOrDefault(copy.path("merchantId").asText(),""));return copy;}
    private synchronized ObjectNode snapshot(String id){
        var rows=s.json.createArrayNode();
        for(var o:orders())if(id.equals(o.path("correlationId").asText()))rows.add(visible(o));
        var m=mandates().path(id);
        return s.obj("correlationId",id,"orders",rows,"stopped",m.path("stopped").asBoolean(),"missing",m.path("missing").asInt());
    }
    @GetMapping("/api/orders")
    synchronized JsonNode list(@RequestHeader("X-Service-Token") String key){s.auth(key);var list=s.json.createArrayNode();for(var o:orders())list.insert(0,visible(o));return list;}
    @GetMapping("/api/orders/{id}")
    synchronized JsonNode detail(@RequestHeader("X-Service-Token") String key,@PathVariable String id){
        s.auth(key);return orders().has(id)?visible(orders().get(id)):snapshot(id);
    }
    @PostMapping("/api/orders/{id}/stop")
    synchronized JsonNode stop(@RequestHeader("X-Service-Token") String key,@PathVariable String id){
        s.auth(key);
        if(mandates().has(id)){mandates().withObjectProperty(id).put("stopped",true);audit(id,"STOP_REQUESTED");s.save(state);}
        return snapshot(id);
    }
    @PostMapping("/api/orders/{id}/refund")
    synchronized JsonNode refund(@RequestHeader("X-Service-Token") String key,@PathVariable String id){
        s.auth(key);var o=order(id);
        String status=o.path("paymentStatus").asText();
        if(status.equals("REFUNDED"))return visible(o);
        if(!status.matches("PAID|REFUND_PENDING"))throw error(409,"INVALID_REFUND");
        apply(id,s.call("POST",merchant(o.path("merchantId").asText())+"/internal/quotes/"+id+"/refund",s.obj()));
        return visible(o);
    }
    @PostMapping("/internal/reset")
    synchronized JsonNode reset(@RequestHeader("X-Service-Token") String key){
        s.auth(key);if(!workers.isEmpty())throw error(409,"ORDERS_IN_PROGRESS");state=s.obj();s.save(state);return s.obj("ok",true);
    }
}