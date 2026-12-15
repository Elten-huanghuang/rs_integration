package com.blamejared.crafttweaker.api.ingredient.transform.type;

public final class TransformDamage {
    private final int amount;
    private final int damage;

    public TransformDamage(int amount) {
        this(amount, 0);
    }

    public TransformDamage(int amount, int damage) {
        this.amount = amount;
        this.damage = damage;
    }

    public int getAmount() {
        return amount;
    }

    public int getDamage() {
        return damage;
    }
}
