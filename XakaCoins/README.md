# XakaCoins

Paper 1.21.11 / Java 21 economy plugin. Provides an integer-only XakaCoins balance through Vault.

## Commands
- `/pay <player> <amount>` — player-to-player transfer.
- `/mpay <player> <amount>` — administrator mint; permission `xakacoins.admin` (default OP).
- `/balance [player]` — check balance.

## Install
Install Vault and XakaCoins in `plugins/`, restart the server, then install/restart XakaAH. XakaAH will detect the Vault economy provider.

Balances and transaction history are stored in SQLite at `plugins/XakaCoins/coins.db`.

## Anti-duplication design
Transfers use one synchronized SQLite transaction: debit only if the sender has enough funds, credit only if the receiver will not exceed the hard balance cap, write an audit row, and commit all changes together. Any error rolls back both sides. Amounts are positive whole numbers only; self-payments and negative balances are rejected.
