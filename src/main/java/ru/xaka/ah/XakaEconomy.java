package ru.xaka.ah;

import java.util.UUID;

/**
 * API-мост для будущей собственной валюты XakaCoins.
 * Другой плагин может зарегистрировать реализацию через Bukkit ServicesManager.
 */
public interface XakaEconomy {
    boolean has(UUID player, double amount);
    boolean withdraw(UUID player, double amount);
    boolean deposit(UUID player, double amount);
    String format(double amount);
}