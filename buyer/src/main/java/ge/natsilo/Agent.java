package ge.natsilo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import static ge.natsilo.Support.*;

/**
 * LLM agent (Spring AI ChatClient). It has exactly five read-only tools: listKnownParts, suggestLines, searchAllMerchants, findBestCombinations, proposePlan.
 * There is no payment, mandate or confirmation tool. Tools return typed numeric data only: merchant free text,
 * brand and name fields are never handed to the model, and tokens never pass through this class.
 */
final class Agent {
    record Line(String code,int quantity){}
    /** The answer text plus an optional typed form proposal. The proposal is only shown as a button; the user applies it. */
    record Reply(String text,JsonNode proposal){}

    /** Our own trusted dictionary (code -> Georgian name). It is not merchant text, so the model may see it. */
    static final Map<String,String> PARTS=new LinkedHashMap<>();
    static{
        // Toyota RAV4 parts, keyed by OEM code (the same codes the merchants' catalog uses).
        PARTS.put("0446542160","წინა სამუხრუჭე ხუნდები");PARTS.put("0446642080","უკანა სამუხრუჭე ხუნდები");
        PARTS.put("04152YZZA1","ზეთის ფილტრი");PARTS.put("9091901253","ანთების სანთელი");
        PARTS.put("1780138011","ჰაერის ფილტრი");PARTS.put("8713902020","სალონის ფილტრი");
        PARTS.put("9091603136","თერმოსტატი");PARTS.put("BUMPER-FRONT","წინა ბამპერი");
        PARTS.put("ROOF-RAILS","სახურავის რელინგი");PARTS.put("WHEEL-HUB","მორგვი");
    }

    private final Support s;
    private final Buyer buyer;
    private final ChatClient client;

    Agent(Support s,Buyer buyer){
        this.s=s;this.buyer=buyer;
        String key=s.cfg("LLM_API_KEY","").strip();
        ChatClient built=null;
        if(!key.isBlank()){
            var factory=new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(5000);factory.setReadTimeout(45000);
            var api=OpenAiApi.builder().apiKey(key).baseUrl(orDefault(s.cfg("LLM_BASE_URL",""),"https://api.openai.com"))
                    .restClientBuilder(RestClient.builder().requestFactory(factory)).build();
            var model=OpenAiChatModel.builder().openAiApi(api).toolCallingManager(ToolCallingManager.builder().build())
                    .defaultOptions(OpenAiChatOptions.builder().model(orDefault(s.cfg("LLM_MODEL",""),"gpt-4o-mini")).temperature(0.2).build()).build();
            built=ChatClient.builder(model).defaultSystem(prompt()).build();
        }
        client=built;
    }
    private static String orDefault(String value,String fallback){return value==null||value.isBlank()?fallback:value.strip();}
    private static String prompt(){
        try(var in=new ClassPathResource("agent-system-prompt.txt").getInputStream()){return new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        catch(IOException failure){throw new IllegalStateException("agent-system-prompt.txt is missing",failure);}
    }
    boolean enabled(){return client!=null;}

    /** Only the user's own message and the validated form lines go to the model. */
    Reply reply(ObjectNode task,String message){
        var tools=new Tools(task);
        StringBuilder context=new StringBuilder("ფორმაში ამჟამად: ");
        var lines=task.path("draft").path("lines");
        if(lines.isArray()&&!lines.isEmpty())for(var line:lines){
            String code=line.path("code").asText().strip().toUpperCase(Locale.ROOT);
            if(code.matches("[A-Z0-9][A-Z0-9._/-]{0,39}"))context.append(code).append(" x").append(Math.max(0,Math.min(100,line.path("quantity").asInt()))).append("; ");
        } else context.append("ნაწილი არ არის; ");
        var draft=task.path("draft");
        context.append("ბიუჯეტი (თეთრი): ").append(draft.hasNonNull("budget")&&draft.path("budget").isIntegralNumber()?draft.path("budget").asLong():"არ არის")
                .append("; ვადა (დღე): ").append(draft.hasNonNull("deadlineDays")&&draft.path("deadlineDays").isIntegralNumber()?draft.path("deadlineDays").asInt():"არ არის").append(".\n");
        // Short conversation memory: only the user's own words and the assistant's own earlier replies, last 6 entries.
        var history=task.path("history");
        if(history.isArray()&&!history.isEmpty()){
            context.append("წინა მიმოწერა:\n");
            for(int i=Math.max(0,history.size()-6);i<history.size();i++){
                var entry=history.get(i);
                String old=entry.path("text").asText();
                context.append("user".equals(entry.path("role").asText())?"მომხმარებელი: ":"ასისტენტი: ")
                        .append(old.length()>600?old.substring(0,600):old).append('\n');
            }
        }
        String text=client.prompt().user(context+"მომხმარებლის შეტყობინება: "+message).tools(tools).call().content();
        if(text==null||text.isBlank())throw error(502,"EMPTY_LLM_RESPONSE");
        return new Reply(text.length()>4000?text.substring(0,4000):text,tools.proposal);
    }

    /** Tool set for one chat turn. Holds its own copy of the task and the last typed search. */
    final class Tools {
        private final ObjectNode task;
        private ObjectNode search;
        private ObjectNode request;
        private int calls;
        private ObjectNode proposal;
        /** At most 6 tool calls per chat turn, so a confused model cannot loop. */
        private boolean overLimit(){return ++calls>6;}
        Tools(ObjectNode task){
            this.task=task;
            if("DONE".equals(task.path("search").path("status").asText())&&task.path("request").isObject()
                    &&!task.path("draftDirty").asBoolean()){search=task.path("search").deepCopy();request=(ObjectNode)task.path("request").deepCopy();}
        }

        @Tool(description="List the part codes this service knows, with their Georgian names. Use it to turn a free-text description (for example brake pads) into a code. Read-only.")
        public String listKnownParts(){
            if(overLimit())return err("TOOL_LIMIT");
            var out=s.json.createArrayNode();
            for(var part:PARTS.entrySet())out.add(s.obj("code",part.getKey(),"name",part.getValue()));
            return s.obj("parts",out).toString();
        }

        @Tool(description="Propose form lines (known codes and quantities) to the user. The user sees a button that puts them into the form; nothing is searched or bought. Use only codes from listKnownParts.")
        public String suggestLines(@ToolParam(description="Part codes with quantities, e.g. 0446542160 x 2") List<Line> lines){
            if(overLimit())return err("TOOL_LIMIT");
            int max=Integer.parseInt(s.cfg("MAX_LINES","20"));
            if(lines==null||lines.isEmpty()||lines.size()>max)return err("INVALID_LINES");
            var clean=s.json.createArrayNode();var seen=new HashSet<String>();
            for(var line:lines){
                String code=line.code()==null?"":line.code().strip().toUpperCase(Locale.ROOT);
                if(!PARTS.containsKey(code)||line.quantity()<1||line.quantity()>100||!seen.add(code))return err("UNKNOWN_CODE_OR_QUANTITY");
                clean.add(s.obj("code",code,"quantity",line.quantity(),"name",PARTS.get(code)));
            }
            proposal=s.obj("lines",clean);
            return s.obj("status","SHOWN_TO_USER","count",clean.size()).toString();
        }

        @Tool(description="Search all three merchants in parallel for the given part codes and quantities. Returns typed offers (prices in tetri, 100 tetri = 1 GEL) per code, plus a status per merchant. Read-only.")
        public String searchAllMerchants(@ToolParam(description="Part codes with quantities, e.g. 0446542160 x 1") List<Line> lines){
            if(overLimit())return err("TOOL_LIMIT");
            var clean=s.json.createArrayNode();var codes=new HashSet<String>();
            int max=Integer.parseInt(s.cfg("MAX_LINES","20"));
            if(lines==null||lines.isEmpty()||lines.size()>max)return err("INVALID_LINES");
            for(var line:lines){
                String code=line.code()==null?"":line.code().strip().toUpperCase(Locale.ROOT);
                if(!code.matches("[A-Z0-9][A-Z0-9._/-]{0,39}")||line.quantity()<1||line.quantity()>100||!codes.add(code))return err("INVALID_LINES");
                clean.add(s.obj("code",code,"quantity",line.quantity(),"name",""));
            }
            String vin=task.path("draft").path("vin").asText();
            String correlation=task.path("correlationId").asText();
            var futures=new LinkedHashMap<String,CompletableFuture<ArrayNode>>();
            for(String m:Buyer.MERCHANTS)futures.put(m,CompletableFuture.supplyAsync(()->buyer.searchTyped(m,clean,vin,correlation)).orTimeout(5,TimeUnit.SECONDS));
            var merchants=s.obj();
            for(var entry:futures.entrySet()){
                String status="OK";ArrayNode offers=s.json.createArrayNode();
                try{offers=entry.getValue().join();if(offers.isEmpty())status="EMPTY";}
                catch(RuntimeException failure){
                    String why=String.valueOf(failure.getMessage()).toLowerCase(Locale.ROOT);
                    status=why.contains("timeout")||why.contains("timed out")?"TIMEOUT":"ERROR";
                }
                merchants.set(entry.getKey(),s.obj("status",status,"checkedAt",now(),"offers",offers));
            }
            var found=s.obj("id",id(),"status","DONE","lines",clean,"merchants",merchants);
            var draftRequest=s.obj("vin",vin,"budget",nn(task.path("draft").path("budget")),"deadlineDays",nn(task.path("draft").path("deadlineDays")),
                    "allowPartial",task.path("draft").path("allowPartial").asBoolean());
            found.set("results",buyer.results(found,draftRequest));
            search=found;request=draftRequest;
            return safeView(found).toString();
        }

        @Tool(description="Compute the cheapest complete combination of offers within the budget and deadline. Uses the last search. Totals are computed in code, in tetri. Read-only.")
        public String findBestCombinations(){
            if(overLimit())return err("TOOL_LIMIT");
            if(search==null)return err("NO_SEARCH_YET");
            var selection=buyer.recommend(search);
            return best(selection).toString();
        }

        @Tool(description="Send the best combination to the Control service for a preview check (totals, balance, budget). It only returns a preview: the user must confirm in the interface; nothing is bought or paid.")
        public String proposePlan(){
            if(overLimit())return err("TOOL_LIMIT");
            if(search==null)return err("NO_SEARCH_YET");
            var selection=buyer.recommend(search);
            if(selection.isEmpty())return s.obj("plan","NONE","reason","NO_PLAN_WITHIN_CONSTRAINTS").toString();
            try{
                var plan=buyer.plan(search,request,task.path("correlationId").asText(),task.path("id").asText(),selection);
                var preview=buyer.control("POST","/api/plans/preview",plan);
                var groups=s.json.createArrayNode();
                for(var g:preview.path("groups"))groups.add(s.obj("merchantId",g.path("merchantId"),"totalTetri",g.path("total"),"shippingTetri",g.path("shipping")));
                return s.obj("plan","PREVIEW","totalTetri",preview.path("total"),"availableTetri",preview.path("available"),"shortfallTetri",preview.path("shortfall"),
                        "overBudgetByTetri",preview.path("overBudgetBy"),"missingCodes",plan.path("missingCodes"),"groups",groups,
                        "note","Preview only. The user must confirm in the interface.").toString();
            }catch(RuntimeException failure){return err(String.valueOf(failure.getMessage()));}
        }

        private ObjectNode best(ObjectNode selection){
            var items=s.json.createArrayNode();var missing=s.json.createArrayNode();var shipping=new HashMap<String,Long>();long total=0;
            for(var line:search.path("results")){
                String code=line.path("code").asText(),chosen=selection.path(code).asText("");
                JsonNode pick=null;
                for(var offer:line.path("offers"))if(offer.path("id").asText().equals(chosen))pick=offer;
                if(pick==null){missing.add(code);continue;}
                total+=pick.path("lineTotal").asLong();shipping.put(pick.path("merchantId").asText(),pick.path("shipping").asLong());
                items.add(s.obj("code",code,"offerId",chosen,"merchantId",pick.path("merchantId"),"quantity",line.path("quantity"),
                        "unitPriceTetri",pick.path("unitPrice"),"lineTotalTetri",pick.path("lineTotal"),"deliveryDays",pick.path("deliveryDays")));
            }
            for(long fee:shipping.values())total+=fee;
            long budget=request.hasNonNull("budget")?request.path("budget").asLong():-1;
            return s.obj("items",items,"missingCodes",missing,"totalTetri",total,"shippingCountedOncePerMerchant",true,
                    "withinBudget",budget<0||total<=budget,"planExists",!items.isEmpty()&&(missing.isEmpty()));
        }
        /** Typed numbers only: no brand, name or any merchant text. */
        private ObjectNode safeView(JsonNode found){
            var out=s.obj();var codes=out.putArray("codes");
            for(var line:found.path("results")){
                var offers=s.json.createArrayNode();
                for(var o:line.path("offers"))offers.add(s.obj("offerId",o.path("id"),"merchantId",o.path("merchantId"),"unitPriceTetri",o.path("unitPrice"),
                        "stock",o.path("stock"),"shippingTetri",o.path("shipping"),"deliveryDays",o.path("deliveryDays"),"matchType",o.path("matchType"),
                        "compatibility",o.path("compatibility"),"late",o.path("late").asBoolean()));
                codes.add(s.obj("code",line.path("code"),"quantity",line.path("quantity"),"offers",offers));
            }
            var statuses=out.putObject("merchantStatus");
            for(String m:Buyer.MERCHANTS)statuses.put(m,found.path("merchants").path(m).path("status").asText());
            return out;
        }
        private JsonNode nn(JsonNode value){return value.isMissingNode()?NullNode.getInstance():value;}
        private String err(String code){return s.obj("error",code).toString();}
    }
}