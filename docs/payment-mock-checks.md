# გადახდის დემო

TBC Checkout-ის ფორმის წყაროებია [access token](https://developers.tbcbank.ge/docs/checkout-get-checkout-access-token), [recurring execution](https://developers.tbcbank.ge/reference/post_v1-tpay-payments-execution), [payment details](https://developers.tbcbank.ge/docs/checkout-get-checkout-payment-details), [cancel](https://developers.tbcbank.ge/docs/checkout-cancel-checkout-payment) და [callback](https://developers.tbcbank.ge/docs/checkout-callback-url).

| გზა | ადგილობრივი იმიტაცია |
| --- | --- |
| `POST /v1/tpay/access-token` | form-urlencoded `client_id, client_secret`, `apikey` ჰედერი, Bearer access token. |
| `POST /v1/tpay/payments/execution` | `money.currency, money.amount, recId, merchantPaymentId, initiator`. `recId`-ში გამოიყენება ადგილობრივი scoped ტოკენი. |
| `GET /v1/tpay/payments/{id}` | აბრუნებს ტრანზაქციის მიმდინარე სტატუსს. |
| `POST /v1/tpay/payments/{id}/cancel` | სრული თანხის დაბრუნების დემო. |
| `POST /callbacks/payment` | მერჩანტი შეტყობინებიდან იღებს მხოლოდ `PaymentId`-ს და შემდეგ სტატუსს GET-ით ამოწმებს. |

დემო მხარდაჭერილი სტატუსებია `Succeeded`, `Failed`, `CancelPaymentProcessing` და `Returned`. შიდა `/internal` მარშრუტები ქმნის/აუქმებს რეზერვს, აძლევს ტოკენს, იძლევა ბანკის სტატუსამდე მისასვლელ საძიებო ინდექსს და აბრუნებს ბალანსს. მათი კონტრაქტი ამ პროექტის სპეციფიკაა.

გაშვებულ დემოში კონტრაქტი და გადახდის სცენარები მოწმდება ბრძანებით

```bash
python checks/smoke.py --reset
```

სკრიპტი ამოწმებს განმეორებით და ერთდროულ დადასტურებას, ერთჯერადი გადახდის ჩანაწერს, მერჩანტის სკოპს, ვადის გასვლას, რეზერვის მოხსნას, ლიმიტს, არასაკმარის თანხას, წარუმატებელ კალათას, შევსებას, Stop-სა და გაურკვეველი სტატუსის გასწორებას. ტესტი რამდენჯერმე ასუფთავებს დემო მონაცემებს.
