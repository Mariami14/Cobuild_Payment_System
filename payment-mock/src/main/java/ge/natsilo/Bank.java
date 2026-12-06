package ge.natsilo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import org.springframework.web.bind.annotation.*;
import org.springframework.scheduling.annotation.Scheduled;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import static ge.natsilo.Support.*;

@RestController
class Bank {
    private final Support s;
    private ObjectNode state;
    Bank(Support s) {
        this.s=s;
        state=s.load();
        if (!state.has("balance")) reset();
    }

    private ObjectNode reset() {
        state=s.obj("balance",50000,"tokens",Map.of(),"payments",Map.of(),"access",Map.of(),"movements",s.json.createArrayNode());
        s.save(state);
        return account();
    }
    private ObjectNode table(String name) { return state.withObjectProperty(name); }
    private long reserved() {
        long total=0;
        for (var t:table("tokens")) if (t.path("status").asText().equals("ISSUED") &&
                Instant.parse(t.path("expiresAt").asText()).isAfter(Instant.now())) total+=t.path("total").asLong();
        return total;
    }
    private ObjectNode account() {
        long pending=0,spent=0;
        for (var m:state.path("movements")) {
            if (m.path("status").asText().equals("PENDING") && m.path("type").asText().equals("TOPUP")) pending+=m.path("amount").asLong();
            if (m.path("type").asText().equals("DEBIT")) spent+=m.path("amount").asLong();
            if (m.path("type").asText().equals("REFUND")) spent-=m.path("amount").asLong();
        }
        long hold=reserved();
        return s.obj("total",state.path("balance").asLong(),"available",state.path("balance").asLong()-hold,"reserved",hold,"spent",spent,"pending",pending,"movements",state.path("movements").deepCopy());
    }
    private ObjectNode movement(String type,long amount,String status,String ref) {
        var m=s.obj("id",id(),"type",type,"amount",amount,"status",status,"at",now(),"correlationId",ref);
        state.withArray("movements").insert(0,m);
        return m;
    }

    @GetMapping("/internal/account")
    synchronized ObjectNode balance(@RequestHeader("X-Service-Token") String service) { s.auth(service); return account(); }

    @PostMapping("/internal/reset")
    synchronized ObjectNode reset(@RequestHeader("X-Service-Token") String service) { s.auth(service); return reset(); }

    @PostMapping("/demo/topup")
    synchronized JsonNode topup(@RequestHeader("X-Service-Token") String service,@RequestBody JsonNode request) {
        s.auth(service);
        long amount=request.path("amount").asLong();
        if (!request.path("amount").isIntegralNumber() || amount<1 || amount>1000000) throw error(400,"INVALID_AMOUNT");
        var topup=movement("TOPUP",amount,"PENDING",""); s.save(state); return topup.deepCopy();
    }

    @PostMapping("/demo/topup/{id}/confirm")
    synchronized JsonNode settle(@RequestHeader("X-Service-Token") String service,@PathVariable String id) {
        s.auth(service);
        for (var row:state.path("movements")) if (row.path("id").asText().equals(id) && row.path("type").asText().equals("TOPUP")) {
            if (row.path("status").asText().equals("PENDING")) {
                ((ObjectNode)row).put("status","DONE");
                state.put("balance",state.path("balance").asLong()+row.path("amount").asLong());
                s.save(state);
            }
            return account();
        }
        throw error(404,"NOT_FOUND");
    }

    @PostMapping("/demo/balance")
    synchronized JsonNode setBalance(@RequestHeader("X-Service-Token") String service,@RequestBody JsonNode request) {
        s.auth(service);
        long amount=request.path("amount").asLong(-1);
        if (amount<reserved() || amount>1000000) throw error(409,"INVALID_AMOUNT");
        state.put("balance",amount);s.save(state);return account();
    }

    @PostMapping("/internal/tokens")
    synchronized JsonNode issue(@RequestHeader("X-Service-Token") String service,@RequestBody JsonNode request) {
        s.auth(service);
        String ref=request.path("merchantPaymentId").asText();
        for (var token: table("tokens")) if (token.path("merchantPaymentId").asText().equals(ref)) return token.deepCopy();
        String merchant=request.path("merchantId").asText();
        long total=request.path("total").asLong();
        if (!merchant.matches("[ABC]") || ref.isBlank() || total<=0) throw error(400,"INVALID_AMOUNT");
        if (total>account().path("available").asLong()) throw error(409,"INSUFFICIENT_FUNDS");
        Instant expires=Instant.parse(request.path("expiresAt").asText());
        if (!expires.isAfter(Instant.now())) throw error(409,"TOKEN_EXPIRED");
        var token=s.obj("token",id(),"merchantId",merchant,"merchantPaymentId",ref,"total",total,"status","ISSUED",
                "expiresAt",expires.toString(),"correlationId",request.path("correlationId").asText(),
                "demoRefund",request.path("demoRefund").asBoolean() && merchant.equals("B"));
        table("tokens").set(token.path("token").asText(),token);
        movement("HOLD",total,"DONE",token.path("correlationId").asText());s.save(state);return token.deepCopy();
    }

    @PostMapping("/internal/tokens/{token}/revoke")
    synchronized JsonNode revoke(@RequestHeader("X-Service-Token") String service,@PathVariable String token) {
        s.auth(service);
        var t=table("tokens").path(token);
        if ("ISSUED".equals(t.path("status").asText())) {
            ((ObjectNode)t).put("status","REVOKED");
            movement("HOLD_RELEASE",t.path("total").asLong(),"DONE",t.path("correlationId").asText());s.save(state);
        }
        return s.obj("revoked",true);
    }

    @PostMapping("/v1/tpay/access-token")
    synchronized JsonNode access(@RequestHeader("apikey") String apiKey,@RequestParam("client_id") String client,
                                 @RequestParam("client_secret") String secret) {
        if (!s.cfg("TBC_API_KEY","demo-api-key").equals(apiKey)
                || !client.matches("[ABC]") || !s.cfg("TBC_CLIENT_SECRET","demo-client-secret").equals(secret)) throw error(401,"UNAUTHORIZED");
        var tokens=table("access");
        var names=tokens.fieldNames();
        var expired=new java.util.ArrayList<String>();
        while(names.hasNext()) { String key=names.next(); if (tokens.path(key).path("until").asLong()<Instant.now().getEpochSecond()) expired.add(key); }
        tokens.remove(expired);
        String key=id(); tokens.set(key,s.obj("merchant",client,"until",Instant.now().plusSeconds(86400).getEpochSecond()));s.save(state);
        return s.obj("access_token",key,"token_type","Bearer","expires_in",86400);
    }

    private String merchant(String api,String bearer) {
        var access=table("access").path(bearer.startsWith("Bearer ") ? bearer.substring(7) : "");
        if (!s.cfg("TBC_API_KEY","demo-api-key").equals(api) || access.path("until").asLong()<Instant.now().getEpochSecond())
            throw error(401,"UNAUTHORIZED");
        return access.path("merchant").asText();
    }

    @PostMapping("/v1/tpay/payments/execution")
    JsonNode execute(@RequestHeader("apikey") String api,@RequestHeader("Authorization") String bearer,
                     @RequestBody String raw) throws InterruptedException {
        JsonNode result;
        String mode;
        String callbackMerchant;
        synchronized(this) {
            String merchant=merchant(api,bearer);
            callbackMerchant=merchant;
            var request=s.parse(raw);
            var money=request.path("money");
            var amount=money.path("amount");
            long minor;
            try {
                if (!money.path("currency").asText().equals("GEL") || !amount.isNumber())
                    throw new ArithmeticException();
                minor=minorUnits(raw);
                if (minor<=0) throw new ArithmeticException();
            } catch (ArithmeticException failure) { throw error(400,"INVALID_AMOUNT"); }
            String ref=request.path("merchantPaymentId").asText();
            var previous=table("payments").path(ref);
            if (previous.has("payId") && previous.path("merchantId").asText().equals(merchant)) return bankView(previous);
            var token=table("tokens").path(request.path("recId").asText());
            if (token.isMissingNode()) throw error(403,"TOKEN_UNKNOWN");
            if (!merchant.equals(token.path("merchantId").asText())) throw error(403,"TOKEN_WRONG_MERCHANT");
            if (!ref.equals(token.path("merchantPaymentId").asText())) throw error(403,"TOKEN_WRONG_ORDER");
            String status=token.path("status").asText();
            if (status.equals("USED")) throw error(409,"TOKEN_ALREADY_USED");
            if (status.equals("EXPIRED")) throw error(409,"TOKEN_EXPIRED");
            if (!status.equals("ISSUED")) throw error(409,"TOKEN_REVOKED");
            if (!Instant.parse(token.path("expiresAt").asText()).isAfter(Instant.now())) throw error(409,"TOKEN_EXPIRED");
            if (minor>token.path("total").asLong()) throw error(409,"TOKEN_LIMIT_EXCEEDED");
            if (minor>state.path("balance").asLong()) throw error(409,"INSUFFICIENT_FUNDS");
            var chaos=table("chaos"); mode=chaos.path(merchant).asText("NONE");
            if (!mode.equals("REFUND_PENDING")) chaos.remove(merchant);
            String payId=id();
            var payment=s.obj("payId",payId,"merchantPaymentId",ref,"merchantId",merchant,"total",minor,
                    "status",mode.equals("FAIL_NEXT") ? "Failed":"Succeeded","correlationId",token.path("correlationId").asText());
            table("payments").set(ref,payment);
            if (!mode.equals("FAIL_NEXT")) {
                payment.put("paidAt",now());
                state.put("balance",state.path("balance").asLong()-minor);
                ((ObjectNode)token).put("status","USED");
                movement("HOLD_RELEASE",token.path("total").asLong(),"DONE",token.path("correlationId").asText());
                movement("DEBIT",minor,"DONE",token.path("correlationId").asText());
                if(token.path("demoRefund").asBoolean())payment.put("status","CancelPaymentProcessing");
            }
            s.save(state);
            result=bankView(payment);
        }
        Thread.startVirtualThread(() -> {
            String merchantId=callbackMerchant;
            String url=s.cfg("MERCHANT_"+merchantId+"_URL","http://127.0.0.1:"+(8081+merchantId.charAt(0)-'A'));
            var notice=s.obj("PaymentId",result.path("payId").asText());
            int repeats=mode.equals("DUPLICATE_CALLBACK")?2:1;
            for(int i=0;i<repeats;i++) try { s.call("POST",url+"/callbacks/payment",notice); } catch(RuntimeException ignored) { /* Polling reconciles. */ }
        });
        if (mode.equals("TIMEOUT_AFTER_COMMIT")) Thread.sleep(4200);
        return result;
    }

    private long minorUnits(String raw) {
        try (var parser=s.json.createParser(raw)) {
            if(parser.nextToken()!=JsonToken.START_OBJECT) throw new ArithmeticException();
            int moneyFields=0; String amount=null;
            while(parser.nextToken()==JsonToken.FIELD_NAME) {
                String field=parser.currentName();
                JsonToken value=parser.nextToken();
                if(!field.equals("money")) {parser.skipChildren();continue;}
                if(++moneyFields>1 || value!=JsonToken.START_OBJECT)throw new ArithmeticException();
                while(parser.nextToken()==JsonToken.FIELD_NAME) {
                    String key=parser.currentName();JsonToken token=parser.nextToken();
                    if(!key.equals("amount")) {parser.skipChildren();continue;}
                    if(amount!=null || !token.isNumeric())throw new ArithmeticException();
                    amount=parser.getText();
                }
            }
            if(amount==null || !amount.matches("[0-9]{1,10}(\\.[0-9]{1,2})?"))throw new ArithmeticException();
            return new BigDecimal(amount).movePointRight(2).longValueExact();
        } catch(IOException failure) {throw new ArithmeticException();}
    }

    private JsonNode bankView(JsonNode payment) {
        String status=payment.path("status").asText();
        return s.obj("payId",payment.path("payId").asText(),"status",status,"currency","GEL",
                "amount",BigDecimal.valueOf(payment.path("total").asLong(),2),"paidAt",payment.path("paidAt").asText(null),"resultCode",status.equals("Failed")?"decline_demo":"approved");
    }

    @GetMapping("/internal/payments/{ref}")
    synchronized JsonNode byReference(@RequestHeader("X-Service-Token") String service,@PathVariable String ref) {
        s.auth(service); var p=table("payments").path(ref); if(p.isMissingNode()) throw error(404,"NOT_FOUND"); return bankView(p);
    }

    @GetMapping("/internal/notifications/{id}")
    synchronized JsonNode notification(@RequestHeader("X-Service-Token") String service,@PathVariable String id) {
        s.auth(service);
        for(var payment:table("payments"))if(payment.path("payId").asText().equals(id))
            return s.obj("merchantPaymentId",payment.path("merchantPaymentId").asText());
        throw error(404,"NOT_FOUND");
    }

    @GetMapping("/v1/tpay/payments/{id}")
    synchronized JsonNode get(@RequestHeader("apikey") String api,@RequestHeader("Authorization") String bearer,@PathVariable String id) {
        return bankView(find(id,merchant(api,bearer)));
    }

    @PostMapping("/v1/tpay/payments/{id}/cancel")
    synchronized JsonNode cancel(@RequestHeader("apikey") String api,@RequestHeader("Authorization") String bearer,@PathVariable String id) {
        var p=find(id,merchant(api,bearer));
        if ("Succeeded".equals(p.path("status").asText())) {
            if ("REFUND_PENDING".equals(table("chaos").path(p.path("merchantId").asText()).asText())) {
                p.put("status","CancelPaymentProcessing");s.save(state);
            } else refund(p);
        }
        return bankView(p);
    }

    private void refund(ObjectNode payment) {
        long amount=payment.path("total").asLong();
        payment.put("status","Returned"); state.put("balance",state.path("balance").asLong()+amount);
        movement("REFUND",amount,"DONE",payment.path("correlationId").asText());s.save(state);
    }

    @Scheduled(fixedDelay=2000)
    synchronized void reconcileExpiredAndPending() {
        boolean changed=false;
        var now=Instant.now();
        for(var token:table("tokens")) if(token.path("status").asText().equals("ISSUED") &&
                !Instant.parse(token.path("expiresAt").asText()).isAfter(now)) {
            ((ObjectNode)token).put("status","EXPIRED");
            movement("HOLD_RELEASE",token.path("total").asLong(),"DONE",token.path("correlationId").asText());changed=true;
        }
        if(changed)s.save(state);
        for(var payment:table("payments")) if(payment.path("status").asText().equals("CancelPaymentProcessing") &&
                !table("chaos").path(payment.path("merchantId").asText()).asText().equals("REFUND_PENDING")) refund((ObjectNode)payment);
    }

    private ObjectNode find(String id,String merchant) {
        for(var p:table("payments")) if (p.path("payId").asText().equals(id) && p.path("merchantId").asText().equals(merchant)) return (ObjectNode)p;
        throw error(404,"NOT_FOUND");
    }

    @PostMapping("/demo/chaos")
    synchronized JsonNode chaos(@RequestHeader("X-Service-Token") String service,@RequestBody JsonNode body) {
        s.auth(service); String merchant=body.path("merchantId").asText(); String mode=body.path("mode").asText();
        if (!merchant.matches("[ABC]") || !mode.matches("NONE|FAIL_NEXT|TIMEOUT_AFTER_COMMIT|DUPLICATE_CALLBACK|REFUND_PENDING")) throw error(400,"INVALID_MODE");
        table("chaos").put(merchant,mode);s.save(state);return s.obj("mode",mode);
    }
}