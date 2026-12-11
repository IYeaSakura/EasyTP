package net.sakurain.mc.easytp.economy;

import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * The bridge used when no economy backend is available.
 *
 * <p>It exists so paid features never need a null check: {@link #isActive()} answers
 * {@code false}, the balance is zero and every withdrawal fails. A caller that checks
 * {@code isActive()} first can explain the situation; one that does not simply cannot charge
 * anybody, which is the safe direction to fail in.</p>
 */
public final class NoopEconomyBridge implements EconomyBridge {

    @Override
    public boolean isActive() {
        return false;
    }

    @NotNull
    @Override
    public String describe() {
        return "NONE";
    }

    @Override
    public double balance(@NotNull UUID uuid) {
        return 0;
    }

    @Override
    public boolean has(@NotNull UUID uuid, double amount) {
        return false;
    }

    @Override
    public boolean withdraw(@NotNull UUID uuid, double amount, @NotNull String reason) {
        return false;
    }

    @Override
    public boolean deposit(@NotNull UUID uuid, double amount, @NotNull String reason) {
        return false;
    }

    @Override
    public boolean transfer(@NotNull UUID from, @NotNull UUID to, double amount, @NotNull String reason) {
        return false;
    }

    @NotNull
    @Override
    public String format(double amount) {
        return String.valueOf(Math.round(amount));
    }

    @NotNull
    @Override
    public String currencyName() {
        return "Money";
    }
}
