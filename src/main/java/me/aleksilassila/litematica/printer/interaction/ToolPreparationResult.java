package me.aleksilassila.litematica.printer.interaction;

/** Result of preparing the held tool before any durability-producing packet is emitted. */
public enum ToolPreparationResult {
    READY,
    HOTBAR_SELECTED,
    SWITCHED_WAITING_SYNC,
    BLOCKED_BY_DURABILITY,
    UNAVAILABLE
}
