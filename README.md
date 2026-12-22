# XakaAH

Auction House plugin for Paper 1.21.11 / Java 21.

## Commands
- `/ah` — open auction
- `/ah sell <price>` — list one item from the main hand

## Features
- Public auction and **Мои товары** tab
- Seller name and price shown on every listing
- Withdraw your own listing; the item is returned
- SQLite persistence across restarts
- Purchase race protection: a listing can transition from ACTIVE to SOLD only once
- Inventory overflow and offline item delivery are persisted in SQLite
- Economy bridge: Vault supported; custom `XakaEconomy` service API is provided for future XakaCoins integration

## Economy
Install Vault and an economy provider to enable purchases, or register an implementation of `ru.xaka.ah.XakaEconomy` from your future XakaCoins plugin. Listing and withdrawing items work without an economy provider; buying is disabled until one is connected.

Build with Java 21 and Maven: `mvn clean package`.
