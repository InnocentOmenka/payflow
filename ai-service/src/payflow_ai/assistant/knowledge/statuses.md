# What transaction statuses mean

## Status meanings
- PENDING: PayFlow accepted the request and is waiting for a final result, for example from Paystack or a bank.
- REVIEW: the transaction was held for a manual check by the PayFlow team before it can complete. Your money is not lost while a transaction is under review.
- SUCCESSFUL: the transaction completed and balances were updated.
- FAILED: the transaction did not complete. Any money reserved for it is returned to your available balance.
- UNKNOWN: PayFlow could not yet confirm the result with an external provider. It keeps checking automatically; do not repeat the payment.
- REVERSED: a completed transaction was later reversed, and a balancing entry restored the money.

## Why a transaction is under review
PayFlow runs automatic risk checks on payments. Unusual amounts or activity can place a transaction in REVIEW. The assistant cannot see or explain the internal risk rules, and cannot approve a review. A PayFlow team member decides.
