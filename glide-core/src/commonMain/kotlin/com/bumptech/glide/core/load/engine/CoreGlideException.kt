package com.bumptech.glide.core.load.engine

/**
 * Multiplatform exception aggregating zero or more failure causes encountered while attempting one
 * or more load or decode paths.
 */
public class CoreGlideException(
    public val detailMessage: String,
    public val causes: List<Throwable> = emptyList(),
) : Exception(detailMessage) {
    /** Creates a [CoreGlideException] with a single [cause]. */
    public constructor(detailMessage: String, cause: Throwable) : this(detailMessage, listOf(cause))

    /** Returns the flattened list of leaf root causes across nested [CoreGlideException]s. */
    public fun getRootCauses(): List<Throwable> {
        val rootCauses = ArrayList<Throwable>()
        addRootCauses(this, rootCauses)
        return rootCauses
    }

    override val message: String
        get() {
            val rootCauses = getRootCauses()
            if (rootCauses.isEmpty()) {
                return detailMessage
            }
            val result = StringBuilder(detailMessage)
            result
                .append("\nThere ")
                .append(
                    if (rootCauses.size == 1) "was 1 root cause:"
                    else "were ${rootCauses.size} root causes:"
                )
            for (cause in rootCauses) {
                result
                    .append('\n')
                    .append(cause::class.simpleName ?: "Throwable")
                    .append('(')
                    .append(cause.message)
                    .append(')')
            }
            return result.toString()
        }

    private fun addRootCauses(throwable: Throwable, rootCauses: MutableList<Throwable>) {
        if (throwable is CoreGlideException) {
            for (cause in throwable.causes) {
                addRootCauses(cause, rootCauses)
            }
        } else {
            rootCauses.add(throwable)
        }
    }
}
