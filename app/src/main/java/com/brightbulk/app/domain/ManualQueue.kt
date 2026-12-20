package com.brightbulk.app.domain

/** Result recorded for one contact inside a manual WhatsApp campaign. */
enum class QueueItemState(val labelAr: String) {
    PENDING("لم يُرسل"),
    SENT("تم الإرسال"),
    SKIPPED("تم التخطي"),
    FAILED("فشل")
}

data class QueueItem(
    val contactId: String,
    val name: String,
    val phone: String,
    val state: QueueItemState = QueueItemState.PENDING,
    val note: String = "",
    val updatedAt: Long = 0L
) {
    val isDone: Boolean get() = state != QueueItemState.PENDING
}

/**
 * A manual WhatsApp campaign: an ordered list of contacts, one result each,
 * and a cursor so the user resumes exactly where they stopped after the app
 * is closed. Pure data so it can be unit-tested without Android.
 */
data class ManualQueue(
    val message: String,
    val items: List<QueueItem>,
    val cursor: Int = 0,
    val createdAt: Long = 0L
) {
    val total: Int get() = items.size
    val sentCount: Int get() = items.count { it.state == QueueItemState.SENT }
    val skippedCount: Int get() = items.count { it.state == QueueItemState.SKIPPED }
    val failedCount: Int get() = items.count { it.state == QueueItemState.FAILED }
    val doneCount: Int get() = items.count { it.isDone }
    val remaining: Int get() = total - doneCount

    /** True when every contact already has a result. */
    val isFinished: Boolean get() = items.isEmpty() || items.all { it.isDone }

    /** 1-based position of the contact being worked on. */
    val position: Int get() = (currentIndex() ?: doneCount) + 1

    fun currentIndex(): Int? {
        if (items.isEmpty()) return null
        val start = cursor.coerceIn(0, items.size)
        for (i in start until items.size) if (!items[i].isDone) return i
        for (i in 0 until start) if (!items[i].isDone) return i
        return null
    }

    fun current(): QueueItem? = currentIndex()?.let { items[it] }

    /** Records a result for the current contact and moves the cursor forward. */
    fun markCurrent(
        state: QueueItemState,
        note: String = "",
        at: Long = System.currentTimeMillis()
    ): ManualQueue {
        val index = currentIndex() ?: return this
        val updated = items.toMutableList()
        updated[index] = updated[index].copy(state = state, note = note, updatedAt = at)
        return copy(items = updated, cursor = nextPending(updated, index + 1))
    }

    /** Puts the most recent result back to pending (undo a wrong confirmation). */
    fun undoLast(at: Long = 0L): ManualQueue {
        val index = items.indexOfLast { it.state != QueueItemState.PENDING }
        if (index < 0) return this
        val updated = items.toMutableList()
        updated[index] = updated[index].copy(state = QueueItemState.PENDING, note = "", updatedAt = at)
        return copy(items = updated, cursor = index)
    }

    fun withMessage(newMessage: String): ManualQueue = copy(message = newMessage)

    fun finished(): ManualQueue = copy(cursor = items.size)

    fun toResults(): List<RecipientResult> = items
        .filter { it.isDone }
        .map { item ->
            RecipientResult(
                contact = Contact(name = item.name, phone = item.phone, optIn = true),
                state = when (item.state) {
                    QueueItemState.SENT -> RecipientState.SENT
                    QueueItemState.SKIPPED -> RecipientState.SKIPPED
                    QueueItemState.FAILED -> RecipientState.FAILED
                    QueueItemState.PENDING -> RecipientState.PENDING
                },
                detail = item.note,
                attempts = 1,
                timestampMs = item.updatedAt
            )
        }

    private fun nextPending(list: List<QueueItem>, start: Int): Int {
        var i = start.coerceAtLeast(0)
        while (i < list.size && list[i].isDone) i++
        return i
    }

    companion object {
        fun build(contacts: List<Contact>, message: String, now: Long = System.currentTimeMillis()) =
            ManualQueue(
                message = message,
                items = contacts.map { QueueItem(it.id, it.displayName, it.phone) },
                cursor = 0,
                createdAt = now
            )
    }
}
