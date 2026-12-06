package ge.natsilo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static ge.natsilo.Support.*;

@RestController
@RequestMapping("/api")
class Buyer {
    static final List<String> MERCHANTS=List.of("A","B","C");
    private final Support s;
    private final String control,bank;
    private final Agent agent;
    private ObjectNode state;

    Buyer(Support s){
        this.s=s;control=s.cfg("CONTROL_BASE_URL","http://127.0.0.1:8090");
        bank=s.paymentBase();
        agent=new Agent(s,this);
        state=s.load();
        for(var task:state.path("tasks"))if(task.path("search") instanceof ObjectNode search){
            if(search.path("status").asText().equals("LOADING")){
                search.put("status","DONE");
                for(var row:search.path("merchants"))if(row.path("status").asText().equals("LOADING"))
                    ((ObjectNode)row).put("status","ERROR");
                search.set("results",results(search,task.path("draft")));
            }
            if(search.path("status").asText().equals("DONE") && !search.has("explanationMode"))
                search.put("explanationMode","UNAVAILABLE");
        }
        s.save(state);
    }
    private String merchant(String m){return s.cfg("MERCHANT_"+m+"_URL","http://127.0.0.1:"+(8081+m.charAt(0)-'A'));}
    JsonNode control(String method,String path,JsonNode data){return s.call(method,control+path,data,15,Map.of());}
    private JsonNode bank(String method,String path,JsonNode data){return s.call(method,bank+path,data);}
    private ObjectNode tasks(){return state.withObjectProperty("tasks");}
    private ObjectNode task(String id){
        var task=tasks().path(id);
        if(!task.isObject())throw error(404,"NOT_FOUND");
        return (ObjectNode)task;
    }
    private void editable(JsonNode task){
        if(task.path("confirmed").asBoolean() || task.path("stopped").asBoolean())throw error(409,"TASK_LOCKED");
    }
    private JsonNode orderStatus(JsonNode task){return control("GET","/api/orders/"+task.path("correlationId").asText(),null);}
    private ObjectNode view(ObjectNode task){
        var copy=task.deepCopy();copy.remove("request");copy.put("llmEnabled",agent.enabled());
        if(task.path("confirmed").asBoolean() || task.has("pendingConfirmation")){
            var group=orderStatus(task);
            if(!group.path("orders").isEmpty()){
                copy.put("confirmed",true);
                copy.set("orders",group.path("orders"));
                int paid=0, failed=0,pending=0;long spent=0;
                for(var order:group.path("orders"))switch(order.path("paymentStatus").asText()){
                    case "PAID"->{paid++;spent+=order.path("total").asLong();}
                    case "REFUNDED"->failed++;
                    case "REFUND_PENDING"->{pending++;spent+=order.path("total").asLong();}
                    case "CREATED","PAYMENT_PENDING"->pending++;
                    default->failed++;
                }
                copy.put("spent",spent);
                String status=group.path("stopped").asBoolean()?"STOPPED":pending>0?"PROCESSING":paid>0 && (failed>0 || group.path("missing").asInt()>0)?"PARTIAL":paid>0?"COMPLETED":"FAILED";
                copy.put("status",status);
            }
        }
        return copy;
    }
    @GetMapping("/me")
    JsonNode me(){return s.obj("name","ავტოსერვისი","available",account().path("available"));}
    @GetMapping("/partners")
    JsonNode partners(){
        var futures=MERCHANTS.stream().map(id->java.util.concurrent.CompletableFuture.supplyAsync(()->{
            boolean healthy;
            try{healthy=s.call("GET",merchant(id)+"/actuator/health",null,2,Map.of()).path("status").asText().equals("UP");}
            catch(RuntimeException failure){healthy=false;}
            return s.obj("id",id,"available",healthy,"integration","MCP");
        })).toList();
        return s.json.valueToTree(futures.stream().map(java.util.concurrent.CompletableFuture::join).toList());
    }
    @PostMapping("/tasks")
    synchronized JsonNode create(){
        String id=id();
        var task=s.obj("id",id,"correlationId",id(),"status","ACTIVE","createdAt",now(),"llmEnabled",agent.enabled(),"draft",s.obj(),"selection",s.obj(),"history",s.json.createArrayNode());
        tasks().set(id,task);s.save(state);return task.deepCopy();
    }
    @GetMapping("/tasks")
    JsonNode list(){
        var copies=new ArrayList<ObjectNode>();
        synchronized(this){for(var task:tasks())copies.add((ObjectNode)task.deepCopy());}
        Collections.reverse(copies);
        return s.json.valueToTree(copies.stream().map(this::view).toList());
    }
    @GetMapping("/tasks/{id}")
    JsonNode detail(@PathVariable String id){
        ObjectNode copy;synchronized(this){copy=task(id).deepCopy();}return view(copy);
    }
    @PutMapping("/tasks/{id}/draft")
    synchronized JsonNode draft(@PathVariable String id,@RequestBody ObjectNode body){
        var task=task(id);editable(task);
        if(body.toString().length()>120000)throw error(400,"INVALID_FORM");
        task.set("draft",body);
        boolean dirty=true;
        try {dirty=!validate(body).equals(task.path("request"));} catch(ResponseStatusException ignored){}
        task.put("draftDirty",dirty);
        if(dirty){task.remove("review");task.put("status","ACTIVE");}
        s.save(state);return s.obj("id",id);
    }
    private ObjectNode validate(ObjectNode raw){
        var normalized=s.obj();
        var lines=normalized.putArray("lines");
        int max=200;
        if(!raw.path("lines").isArray() || raw.path("lines").isEmpty() || raw.path("lines").size()>max)throw error(400,"INVALID_LINES");
        var codes=new HashSet<String>();
        for(var line:raw.path("lines")){
            String code=line.path("code").asText().strip().toUpperCase(Locale.ROOT);
            String name=line.path("name").asText().strip();
            if(code.isEmpty() && name.isEmpty())throw error(400,"PART_REQUIRED");
            if(!code.isEmpty() && !code.matches("[A-Z0-9][A-Z0-9._/-]{0,39}"))throw error(400,"INVALID_CODE");
            int qty=line.path("quantity").asInt(1);
            if(line.hasNonNull("quantity") && (!line.path("quantity").isIntegralNumber() || qty<1 || qty>100))
                throw error(400,"INVALID_QUANTITY");
            String key=code.isEmpty()?"@"+lines.size():code;
            if(!codes.add(code.isEmpty()?"@"+name.toLowerCase(Locale.ROOT):code))throw error(400,"DUPLICATE_CODE");
            lines.add(s.obj("code",code,"key",key,"quantity",qty,"name",name.substring(0,Math.min(100,name.length()))));
        }
        if(raw.hasNonNull("budget") && (!raw.path("budget").isIntegralNumber() || raw.path("budget").asLong()<1 || raw.path("budget").asLong()>100000000))
            throw error(400,"INVALID_BUDGET");
        if(raw.hasNonNull("deadlineDays") && (!raw.path("deadlineDays").isIntegralNumber() || raw.path("deadlineDays").asInt()<1 || raw.path("deadlineDays").asInt()>365))
            throw error(400,"INVALID_DEADLINE");
        for(String name:List.of("budget","deadlineDays"))normalized.set(name,raw.path(name).isMissingNode()?NullNode.getInstance():raw.path(name));
        for(String name:List.of("description","vin")){
            String value=raw.path(name).asText().strip();
            normalized.put(name,value.substring(0,Math.min(value.length(),name.equals("vin")?80:1500)));
        }
        normalized.put("allowPartial",raw.path("allowPartial").asBoolean());
        normalized.put("continueSearch",raw.path("continueSearch").asBoolean() && normalized.hasNonNull("deadlineDays"));
        return normalized;
    }
    @PostMapping("/tasks/{id}/search")
    synchronized JsonNode search(@PathVariable String id,@RequestBody ObjectNode raw){
        var task=task(id);editable(task);
        var draft=validate(raw);
        var search=s.obj("id",id(),"status","LOADING","lines",draft.path("lines"),"merchants",Map.of());
        for(String m:MERCHANTS)search.withObjectProperty("merchants").set(m,s.obj("status","LOADING","offers",List.of()));
        task.set("search",search);task.set("draft",draft);task.set("request",draft);task.put("draftDirty",false);task.set("selection",s.obj());task.remove("allowPartialSelection");
        task.remove("review");task.put("status","ACTIVE");s.save(state);
        String run=search.path("id").asText(),correlation=task.path("correlationId").asText();
        for(String merchant:MERCHANTS)Thread.startVirtualThread(()->fetch(id,run,correlation,merchant,draft));
        return search.deepCopy();
    }
    /** Reads one merchant over MCP and lets the Control firewall turn the answer into typed offers. */
    ArrayNode searchTyped(String merchant,JsonNode lines,String vin,String correlation){
        var searchLines=s.json.createArrayNode();
        for(var line:lines)searchLines.add(s.obj("code",line.path("code").asText(),"name",line.path("name").asText(),
                "quantity",line.path("quantity").asInt(1),"key",line.path("key").asText(line.path("code").asText())));
        var transport=HttpClientStreamableHttpTransport.builder(merchant(merchant)).endpoint("/mcp")
                .openConnectionOnStartup(false).connectTimeout(Duration.ofSeconds(1)).build();
        try(var mcp=McpClient.sync(transport).requestTimeout(Duration.ofSeconds(3)).initializationTimeout(Duration.ofSeconds(3)).build()){
            mcp.initialize();
            var result=mcp.callTool(new McpSchema.CallToolRequest("search_offers",Map.of("lines",s.json.convertValue(searchLines,List.class),"vin",vin)));
            if(Boolean.TRUE.equals(result.isError()) || result.content().isEmpty() || !(result.content().getFirst() instanceof McpSchema.TextContent data))
                throw error(502,"INVALID_RESPONSE");
            var payload=s.parse(data.text());
            if(payload.isTextual())payload=s.parse(payload.asText());
            var ingested=control("POST","/api/firewall/ingest",s.obj("correlationId",correlation,"merchantId",merchant,"payload",payload));
            return (ArrayNode)ingested.path("offers").deepCopy();
        }
    }
    private void fetch(String id,String run,String correlation,String merchant,JsonNode draft){
        ArrayNode clean=s.json.createArrayNode();String status="OK";String checked=now();
        try {
            clean=searchTyped(merchant,draft.path("lines"),draft.path("vin").asText(),correlation);
            status=clean.isEmpty()?"EMPTY":"OK";
        }catch(RuntimeException fail){
            String message=String.valueOf(fail.getMessage()).toLowerCase(Locale.ROOT);
            status=message.contains("timeout") || message.contains("timed out")?"TIMEOUT":"ERROR";
            org.slf4j.LoggerFactory.getLogger(Buyer.class).debug("Merchant {} search: {}",merchant,status);
        }
        synchronized(this){
            var task=tasks().path(id);
            var search=task.path("search");
            if(!run.equals(search.path("id").asText()) || !search.path("status").asText().equals("LOADING"))return;
            ((ObjectNode)search).withObjectProperty("merchants").set(merchant,s.obj("status",status,"checkedAt",checked,"offers",clean));
            ((ObjectNode)search).set("results",results(search,draft));
            boolean finished=true;
            for(var m:search.path("merchants"))if(m.path("status").asText().equals("LOADING"))finished=false;
            if(finished){
                ((ObjectNode)search).put("status","DONE");
                var recommended=recommend(search);
                ((ObjectNode)search).set("recommendedSelection",recommended);
                ((ObjectNode)task).set("selection",recommended.deepCopy());
            }
            s.save(state);
            if(finished && agent.enabled()) {
                var snapshot=search.deepCopy();
                Thread.startVirtualThread(()->explainSearch(id,run,snapshot));
            }
        }
    }
    private void explainSearch(String id,String run,JsonNode search){
        String text="";
        String mode="LLM";
        try{text=agent.explainResults(search);}
        catch(RuntimeException failure){mode="UNAVAILABLE";}
        synchronized(this){
            var current=tasks().path(id).path("search");
            if(!(current instanceof ObjectNode object) || !run.equals(current.path("id").asText()))return;
            object.put("explanation",text).put("explanationMode",mode);
            s.save(state);
        }
    }
    ArrayNode results(JsonNode search,JsonNode draft){
        var result=s.json.createArrayNode();
        for(var line:search.path("lines")){
            String code=line.path("code").asText(), key=line.path("key").asText(code);
            int quantity=line.path("quantity").asInt();
            var available=new ArrayList<JsonNode>();var progress=s.obj();
            for(String merchant:MERCHANTS){
                var m=search.path("merchants").path(merchant);
                boolean found=false;
                for(var offer:m.path("offers"))if(key.equals(offer.path("requestKey").asText(offer.path("code").asText()))){
                    var display=((ObjectNode)offer).deepCopy();
                    display.put("lineTotal",quantity*display.path("unitPrice").asLong());
                    if(draft.hasNonNull("deadlineDays") && display.path("deliveryDays").asInt()>draft.path("deadlineDays").asInt())
                        display.put("late",true);
                    available.add(display);found=true;
                }
                String status=m.path("status").asText();
                progress.set(merchant,s.obj("status",status.equals("OK") && !found?"EMPTY":status,"checkedAt",m.path("checkedAt").asText()));
            }
            available.sort(Comparator.comparingLong((JsonNode o)->o.path("lineTotal").asLong()).thenComparing(o->o.path("id").asText()));
            String outcome=available.stream().anyMatch(o->o.path("stock").asInt()>=quantity)
                    ? "FOUND" : !available.isEmpty() ? "OUT_OF_STOCK" : "NOT_FOUND";
            if(available.isEmpty())for(var merchantStatus:progress){
                if(!Set.of("OK","EMPTY").contains(merchantStatus.path("status").asText()))outcome="UNVERIFIED";
            }
            result.add(s.obj("key",key,"code",code,"quantity",quantity,"name",line.path("name").asText(),
                    "offers",available.stream().limit(10).toList(),"progress",progress,"outcome",outcome));
        }
        return result;
    }
    boolean selectable(JsonNode offer,int qty){
        return offer.path("stock").asInt()>=qty && !offer.path("compatibility").asText().equals("NO") && !offer.path("late").asBoolean();
    }
    ObjectNode recommend(JsonNode search){
        ObjectNode best=s.obj();long minimum=Long.MAX_VALUE;int bestCount=-1;
        for(int subset=1;subset<8;subset++){
            var selected=s.obj();var shipping=new HashMap<String,Long>();long total=0;int count=0;
            for(var line:search.path("results")){
                for(var offer:line.path("offers")){
                    String merchant=offer.path("merchantId").asText();
                    if((subset & (1<<MERCHANTS.indexOf(merchant)))==0 || !selectable(offer,line.path("quantity").asInt()) ||
                            !offer.path("matchType").asText().equals("EXACT") || !offer.path("compatibility").asText().equals("YES"))continue;
                    selected.put(line.path("key").asText(line.path("code").asText()),offer.path("id").asText());count++;
                    total+=offer.path("lineTotal").asLong();shipping.put(merchant,offer.path("shipping").asLong());break;
                }
            }
            for(long fee:shipping.values())total+=fee;
            if(count>bestCount || count==bestCount && total<minimum){best=selected;minimum=total;bestCount=count;}
        }
        return best;
    }
    @GetMapping("/tasks/{id}/search")
    synchronized JsonNode search(@PathVariable String id){
        var task=task(id);
        var search=task.path("search");
        if(!search.isObject())return s.obj("status","NONE");
        var view=((ObjectNode)search).deepCopy();view.set("selection",task.path("selection"));
        return view;
    }
    private ObjectNode plan(ObjectNode task,ObjectNode selection){
        var search=task.path("search");var request=task.path("request");
        if(task.path("draftDirty").asBoolean() || !search.path("status").asText().equals("DONE") || request.isMissingNode())throw error(409,"SEARCH_NOT_READY");
        var result=plan(search,request,task.path("correlationId").asText(),task.path("id").asText(),selection);
        if(task.path("allowPartialSelection").asBoolean())result.put("allowPartial",true);
        return result;
    }
    ObjectNode plan(JsonNode search,JsonNode request,String correlation,String taskId,JsonNode selection){
        var result=s.obj("vin",request.path("vin"),"budget",request.path("budget"),"deadlineDays",request.path("deadlineDays"),
                "allowPartial",request.path("allowPartial"),"correlationId",correlation,"taskId",taskId);
        var lines=result.putArray("lines");var missing=result.putArray("missingCodes");
        for(var line:search.path("results")){
            String code=line.path("code").asText();
            String rowKey=line.path("key").asText(code);
            var choice=selection.path(rowKey);
            String chosen=choice.isObject()?choice.path("offerId").asText():choice.asText("SKIP");
            var requestedQuantity=choice.path("quantity");
            int quantity=requestedQuantity.asInt(line.path("quantity").asInt());
            if(choice.isObject() && (!requestedQuantity.isIntegralNumber() || !requestedQuantity.canConvertToInt() || quantity<1 || quantity>100))
                throw error(400,"INVALID_QUANTITY");
            boolean found=false;
            for(var offer:line.path("offers")) if(chosen.equals(offer.path("id").asText()) && selectable(offer,quantity)){
                var selected=((ObjectNode)offer).deepCopy();
                selected.put("offerId",chosen).put("quantity",quantity).put("requestedCode",code)
                        .put("requestedName",line.path("name").asText());
                lines.add(selected);found=true;break;
            }
            if(!found){
                if(!chosen.equals("SKIP"))throw error(409,"OFFER_UNAVAILABLE");
                missing.add(code.isEmpty()?line.path("name").asText():code);
            }
        }
        result.put("missing",missing.size());
        return result;
    }
    @PutMapping("/tasks/{id}/selection")
    synchronized JsonNode selection(@PathVariable String id,@RequestBody ObjectNode body){
        var task=task(id);editable(task);
        if(!(body.path("choices") instanceof ObjectNode choices))throw error(400,"INVALID_SELECTION");
        var plan=plan(task,choices);
        var preview=control("POST","/api/plans/preview",plan);
        task.set("selection",choices);task.put("allowPartialSelection",body.path("allowPartial").asBoolean());task.remove("review");task.put("status","ACTIVE");s.save(state);
        return preview;
    }
    @PostMapping("/tasks/{id}/review")
    synchronized JsonNode review(@PathVariable String id){
        var task=task(id);editable(task);
        var plan=plan(task,task.withObjectProperty("selection"));
        var result=((ObjectNode)control("POST","/api/plans/preview",plan)).deepCopy();
        result.put("reviewId",id());result.set("missingCodes",plan.path("missingCodes"));result.set("budget",plan.path("budget"));
        result.set("allowPartial",plan.path("allowPartial"));task.set("review",result);task.put("status","AWAITING_CONSENT");s.save(state);
        return result.deepCopy();
    }
    @PostMapping("/tasks/{id}/confirm")
    synchronized JsonNode confirm(@PathVariable String id,@RequestBody JsonNode body){
        var task=task(id);
        if(task.path("confirmed").asBoolean() && task.path("confirmationKey").asText().equals(body.path("idempotencyKey").asText()))return view(task);
        editable(task);
        var review=task.path("review");
        String key=body.path("idempotencyKey").asText();
        if(key.isBlank() || !review.has("reviewId") || !review.path("reviewId").asText().equals(body.path("reviewId").asText()))throw error(409,"REVIEW_REQUIRED");
        var plan=plan(task,task.withObjectProperty("selection"));
        plan.put("approvedTotal",review.path("total").asLong()).put("idempotencyKey",key)
                .put("partialConsent",body.path("partialConsent").asBoolean()).put("unknownConsent",body.path("unknownConsent").asBoolean());
        task.put("pendingConfirmation",key);s.save(state);
        try{
            control("POST","/api/mandates",plan);
            task.put("confirmed",true).put("confirmationKey",key);
            task.remove("pendingConfirmation");s.save(state);return view(task);
        }catch(ResponseStatusException failure){
            if(failure.getStatusCode().value()<500){task.remove("pendingConfirmation");s.save(state);}
            if(Set.of("PRICE_CHANGED","OUT_OF_STOCK","DEADLINE_UNAVAILABLE").contains(failure.getReason())){
                var request=((ObjectNode)task.path("request")).deepCopy();search(id,request);
            }
            throw failure;
        }
    }
    @PostMapping("/tasks/{id}/stop")
    synchronized JsonNode stop(@PathVariable String id){
        var task=task(id);
        control("POST","/api/orders/"+task.path("correlationId").asText()+"/stop",s.obj());
        task.put("stopped",true);task.put("status","STOPPED");s.save(state);return view(task);
    }
    @GetMapping("/audit/{correlationId}")
    JsonNode audit(@PathVariable String correlationId){return control("GET","/api/audit/"+correlationId,null);}
    private ObjectNode orderView(JsonNode order){
        var result=((ObjectNode)order).deepCopy();
        synchronized(this){
            var task=tasks().path(order.path("taskId").asText());
            if(task.isObject())result.set("taskRequest",task.path("draft"));
        }
        return result;
    }
    @GetMapping("/orders")
    JsonNode orders(){
        var result=s.json.createArrayNode();
        for(var order:control("GET","/api/orders",null))result.add(orderView(order));
        return result;
    }
    @GetMapping("/orders/{id}")
    JsonNode order(@PathVariable String id){
        var result=control("GET","/api/orders/"+id,null);
        if(!result.hasNonNull("id"))throw error(404,"NOT_FOUND");
        return orderView(result);
    }
    @PostMapping("/orders/{id}/refund")
    JsonNode refund(@PathVariable String id){return control("POST","/api/orders/"+id+"/refund",s.obj());}
    @GetMapping("/balance")
    JsonNode account(){return control("GET","/api/account",null);}
    @PostMapping("/balance/topups")
    JsonNode topup(@RequestBody JsonNode body){return bank("POST","/demo/topup",body);}
    @PostMapping("/balance/topups/{id}/confirm")
    JsonNode settle(@PathVariable String id){return bank("POST","/demo/topup/"+id+"/confirm",s.obj());}
    @PostMapping("/demo/balance")
    JsonNode demoBalance(@RequestBody JsonNode body){return bank("POST","/demo/balance",body);}
    @PostMapping("/demo/chaos")
    JsonNode demoChaos(@RequestBody JsonNode body){return bank("POST","/demo/chaos",body);}
    @PostMapping("/demo/merchant/{id}")
    JsonNode demoMerchant(@PathVariable String id,@RequestBody JsonNode body){
        if(!MERCHANTS.contains(id))throw error(404,"NOT_FOUND");
        return s.call("POST",merchant(id)+"/demo/merchant",body);
    }
    @PostMapping("/demo/reset")
    synchronized JsonNode reset(){
        control("POST","/internal/reset",s.obj());
        for(String m:MERCHANTS)s.call("POST",merchant(m)+"/internal/reset",s.obj());
        var reset=bank("POST","/internal/reset",s.obj());state=s.obj();s.save(state);return reset;
    }
    @PostMapping("/tasks/{id}/chat")
    JsonNode chat(@PathVariable String id,@RequestBody JsonNode body){
        String message=body.path("message").asText().strip();
        if(message.isBlank() || message.length()>1500)throw error(400,"INVALID_MESSAGE");
        ObjectNode snapshot;
        synchronized(this){snapshot=task(id).deepCopy();}
        String text="ჩაწერე ნაწილის კოდი ან დასახელება ფორმაში, შემდეგ დააჭირე „მოიძიე შეთავაზებები“. შეთავაზების შეცვლა შეგიძლია საბოლოო დადასტურებამდე.";
        String mode="DEMO";
        if(agent.enabled()){
            try{text=agent.reply(snapshot,message);mode="LLM";}
            catch(RuntimeException failure){
                org.slf4j.LoggerFactory.getLogger(Buyer.class).warn("LLM unavailable: {}",failure.getClass().getSimpleName());
                text="ხელოვნური ინტელექტი ახლა მიუწვდომელია. ძებნა და შეკვეთა ფორმით ჩვეულებრივად შეგიძლია.";mode="FALLBACK";
            }
        } else {
            var matches=new LinkedHashSet<String>();
            var tokens=java.util.regex.Pattern.compile("(?i)\\b[A-Z]{2,}-[A-Z0-9]+\\b").matcher(message);
            while(tokens.find())matches.add(tokens.group().toUpperCase(Locale.ROOT));
            if(!matches.isEmpty())text="შესაძლო კოდები: "+String.join(", ",matches)+". გადაამოწმე და ჩაწერე ფორმაში.";
            else if(snapshot.path("search").path("results").size()>0) text="შეთავაზებებში ფასები ერთ ცალზეა. საბოლოო კალათაში მიწოდება თითო მერჩანტზე ერთხელ ითვლება. არჩეული სია გადაამოწმე შეძენამდე.";
        }
        synchronized(this){
            var task=task(id);task.withArray("history").add(s.obj("role","user","text",message)).add(s.obj("role","assistant","text",text,"mode",mode));
            s.save(state);
        }
        return s.obj("text",text,"mode",mode);
    }
}