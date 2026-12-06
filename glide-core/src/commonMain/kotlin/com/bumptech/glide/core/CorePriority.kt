package com.bumptech.glide.core

/**
 * Priorities for completing loads. If more than one load is queued at a time, the load with the
 * higher priority will be started first. Priorities are considered best effort; there are no
 * guarantees about the order in which loads will start or finish.
 */
public enum class CorePriority {
    IMMEDIATE,
    HIGH,
    NORMAL,
    LOW,
}
