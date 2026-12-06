# Buyer-ის JSON API

ბაზა `http://localhost:8080/api`. ფულადი ველები მთელ თეთრებშია და ვალუტაა GEL. კლიენტი იღებს JSON-ს, ცვლილების მოთხოვნებისთვის კი აგზავნის `Content-Type: application/json`-ს. ძიება და შეკვეთის სტატუსები დამოუკიდებლად მოწმდება. შეცდომის პასუხში `message` შეიცავს კოდს, რომელსაც UI ქართულად თარგმნის.

| მეთოდი და გზა | მოთხოვნა | პასუხის ძირითადი ველები |
| --- | --- | --- |
| `GET /me` | — | `name, available` |
| `GET /partners` | — | `[{id, available, integration}]` |
| `POST /tasks` | `{}` | `id, correlationId, status, draft, history` |
| `GET /tasks` · `GET /tasks/{id}` | — | Task ან Task-ების სია. შეიცავს `draft, search, selection, review, orders`, როცა ხელმისაწვდომია |
| `PUT /tasks/{id}/draft` | ფორმის ობიექტი | `id` |
| `POST /tasks/{id}/search` | ქვემოთ მოცემული ფორმა | `id, status, lines, merchants` |
| `GET /tasks/{id}/search` | — | `status, lines, merchants, results, selection` |
| `PUT /tasks/{id}/selection` | `{"choices":{"BP-01":"A-1","OF-01":"SKIP"}}` | ჯამები და კალათები |
| `POST /tasks/{id}/review` | `{}` | `reviewId, groups, total, available, shortfall, overBudgetBy, missingCodes, allowPartial, budget` |
| `POST /tasks/{id}/confirm` | `reviewId, idempotencyKey, partialConsent, unknownConsent` | Task შეკვეთებით და სტატუსით |
| `POST /tasks/{id}/stop` | `{}` | Task განახლებული სტატუსით |
| `POST /tasks/{id}/chat` | `{"message":"BP-01 მჭირდება"}` | `text, mode` (`LLM`, `DEMO` ან `FALLBACK`) |
| `GET /audit/{correlationId}` | — | აუდიტის ჩანაწერები (დრო, ტიპი, მერჩანტი, თანხა, კოდი); ტოკენი არასოდეს ჩანს |
| `GET /orders` · `GET /orders/{id}` | — | Order ან Order-ების სია. შეიცავს `id, merchantId, correlationId, lines, shipping, total, paymentStatus, deliveryStatus, events, lastCheckedAt` |
| `POST /orders/{id}/refund` | `{}` | განახლებული შეკვეთა |
| `GET /balance` | — | `available, reserved, spent, pending, movements` |
| `POST /balance/topups` | `{"amount":2500}` | შევსების მოძრაობა `PENDING` სტატუსით |
| `POST /balance/topups/{id}/confirm` | `{}` | განახლებული ბალანსი |

ძიების ფორმის მაგალითი

```json
{
  "description": "",
  "vin": "",
  "budget": 8500,
  "deadlineDays": 3,
  "allowPartial": false,
  "continueSearch": false,
  "lines": [
    {"code":"BP-01", "quantity":1},
    {"code":"OF-01", "quantity":1},
    {"code":"SP-01", "quantity":4}
  ]
}
```

`budget` და `deadlineDays` შეიძლება იყოს `null`. `results` არის თითო კოდზე ჯგუფი, ველებით `code, quantity, name, offers, progress`. შეთავაზების იდენტიფიკატორია `id`. `selection` ამ კოდებს შეთავაზების ID-ებთან აკავშირებს. `groups` მერჩანტების კალათებია. `overBudgetBy` არის `null`, თუ ბიუჯეტი არ არის მითითებული.

ფრონტი სტატუსს ეკითხება ყოველ წამში ჩატიდან. `reviewId` საჭიროა თანხმობისთვის. ერთი review-ის განმეორებით დადასტურებაზე იგივე `idempotencyKey` გამოიყენე. გადახდის, ტოკენის და მანდატის შიდა API-ები ბრაუზერის კონტრაქტში არ შედის.

დემო დამხმარე გზებია `POST /demo/reset`, `POST /demo/balance`, `POST /demo/chaos` და `POST /demo/merchant/{id}`. ისინი ცვლიან სინთეზურ მონაცემებს. დემო მხოლოდ loopback მისამართზე ირთვება.
