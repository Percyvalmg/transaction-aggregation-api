# Category taxonomy

Fixed, two-level taxonomy for SPEC-transaction-aggregation-api, oriented to small-business bookkeeping. Seeded as reference data by migration with stable category codes; not a Java enum. Customers cannot add categories.

## Categories

| Group | Category | Typical signal |
|---|---|---|
| Income | Sales revenue | POS settlements, card acquiring credits |
| Income | Other income | Interest, refunds received |
| Cost of sales | Stock & supplies | Wholesaler MCCs, supplier keywords |
| Operating | Payroll & wages | "salary", "wages" in EFT references |
| Operating | Rent & premises | "rent", "lease" |
| Operating | Utilities | Electricity, water, municipal |
| Operating | Telecoms & internet | MCC 4814, ISP names |
| Operating | Fuel & transport | MCC 5541, 5542, tolls |
| Operating | Vehicle & equipment | Repairs, hardware MCCs |
| Operating | Software & subscriptions | SaaS merchant names |
| Operating | Marketing & advertising | Ad platform names |
| Operating | Professional services | Accountants, legal |
| Operating | Insurance | Insurer names |
| Operating | Travel & entertainment | Airline, hotel, restaurant MCCs |
| Financial | Bank fees & interest | Fee descriptors |
| Financial | Loan repayments | Loan references |
| Statutory | Tax & levies | SARS, VAT, PAYE, UIF |
| Movements | Transfers | Own-account transfers |
| Movements | Cash withdrawals & deposits | ATM, cash voucher |
| Uncategorised | Uncategorised | No rule matched |

Signals are illustrative. The MCC map and keyword rule set are built during implementation.

## Rules

- Precedence: customer override on the transaction, then MCC mapping (a transaction with a merchant category code) or keyword rules (a transaction without one), then Uncategorised. A code with no mapping is Uncategorised. The categoriser applies the rules; the query API applies the override.
- Uncategorised is a real category meaning that no rule matched. The categoriser never returns an empty category.
- A transaction that has not yet been categorised has the status awaiting categorisation and no category. It is never shown as Uncategorised.
- Transfers is the only category excluded from spend totals.
- Aggregates roll up by category and by group. Amounts awaiting categorisation are reported as a separate figure, in no category or group total.
- An override must name a category in this taxonomy.
