# GAIA-ს ინსტრუქცია ↔ ეს პროექტი

UI არ შეცვლილა (`buyer/src/main/resources/static`, `templates`, `messages_ka.properties`). ბექი მას მოერგო. ქვემოთ: რა იყო შეუსაბამო და რა შეიცვალა.

| GAIA-ს წესი | რა იყო | რა გაკეთდა |
| --- | --- | --- |
| LLM ჩვეულებრივი `ChatClient`, სამი ინსტრუმენტი, პრომპტი ცალკე ფაილში | პირდაპირ `OpenAiChatModel.call`, ფაქტები ტექსტში ჩაკრული | `Agent.java`: ChatClient + `searchAllMerchants`, `findBestCombinations`, `proposePlan`; პრომპტი `agent-system-prompt.txt`-ში; გადახდის ინსტრუმენტი არ არსებობს |
| წესი 6: LLM-ს თავისუფალი ტექსტი არ ეძლევა | ფილტრი Buyer-ში | Firewall გადავიდა Control-ში (`POST /api/firewall/ingest`). `description` და `note` ივარდება, უცნობი ველი ან არასწორი ტიპი (მაგ. ფასი სტრიქონად) მთელ შეთავაზებას აუქმებს. ბრენდი/სახელი UI-სთვის ინახება გასუფთავებული, LLM-ს არ ეძლევა |
| Hostile დემო: გეგმა იგივე რჩება | hostile რეჟიმი უცნობ ველს ყველა შეთავაზებაში ამატებდა | hostile = ინექციის ტექსტი (ივარდება) + ერთი სატყუარა შეთავაზება უცნობი ველით (უარყოფილია). გეგმა 84.00 ₾ რჩება |
| წესი 9: აუდიტი ერთი ტიპოლოგიით | სტატუსის სახელები (`PAID`, `FAILED`) | ტიპები: `PLAN_RECEIVED`, `PLAN_REJECTED`, `MANDATE_SIGNED`, `MANDATE_APPROVED`, `TOKEN_ISSUED`, `PAYMENT_STARTED`, `PAYMENT_SUCCEEDED`, `PAYMENT_FAILED`, `STATUS_UNKNOWN`, `RECONCILED`, `REFUNDED`, `STOP_REQUESTED`, firewall-ის ორი ტიპი; ველები: merchantId, amount, code. ტოკენი არასოდეს იწერება |
| მანდატი: nonce, ლიმიტი, ვადა 15 წთ; ტოკენი 2 წთ | ერთი ვადა 280 წმ ორივესთვის | ხელმოწერილ პირობებში `nonce`, `limit`, `deadlineDays`; მანდატი 15 წთ, ტოკენი `TOKEN_TTL_SECONDS` (120). ხელმოწერის შეუსაბამობისას შეკვეთები `FAILED` ხდება და ციკლი არ მეორდება |
| წესი 3: PaymentAttempt ჯერ, ზარი მერე; timeout → `STATUS_UNKNOWN` | იყო, ოღონდ ერთი `PAYMENT_PENDING` სტატუსით | თითო შეკვეთას აქვს `attempt` (`STARTED`, `STATUS_UNKNOWN`, `SUCCEEDED`, `FAILED`, `REFUNDED`), UI-ის სტატუსები იგივეა |
| Reconcile: მაქსიმუმ 6 ცდა | დაუსრულებელი 2.5 წმ ინტერვალით | კავშირის შეცდომაზე მაქსიმუმ `RECONCILE_MAX_CHECKS` (6), შემდეგ მხოლოდ ხელით `POST /api/reconcile`; გადახდა `FAILED` ხდება მხოლოდ მაშინ, როცა ბანკს ჩანაწერი არ აქვს და ტოკენის ვადა გავიდა. გაშვებისას მთვლელები ნულდება |

## შეგნებული გადახრები GAIA-დან (UI-ის გამო)

- ძიება ხდება Buyer-იდან MCP-ით და შედეგს Control-ის firewall ასუფთავებს. მერჩანტის `complete` MCP-ში არ არის.
- ბრენდი და სახელი ეკრანზე ჩანს (UI მოითხოვს), ამიტომ ისინი ინახება გასუფთავებული (ასოები, ციფრები, მცირე პუნქტუაცია, მაქს. 100 სიმბოლო), მაგრამ LLM-ს არასოდეს ეძლევა.
- `proposePlan` არის გადამოწმება, არა მანდატი: მანდატს ქმნის მხოლოდ `POST /tasks/{id}/confirm` მომხმარებლის დაჭერის შემდეგ.
- ტოკენი და hold ბანკის mock-ის ჩვენი წინადადებაა და არა TBC-ის ფუნქცია.

## რა არ გადამოწმებულა

ეს ცვლილებები დაიწერა სანდბოქსში, სადაც Maven Central დაბლოკილია, ამიტომ **არ აგებულა და არ გაშვებულა**. Java ფაილები სინტაქსურად შემოწმდა, დანარჩენი შესამოწმებელია: `./mvnw clean package`, `./run-all.sh`, `python checks/smoke.py --reset`, შემდეგ `checks/llm_smoke.py` (იხ. README).
