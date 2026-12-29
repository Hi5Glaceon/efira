package com.efira.app.modem.log

/** A step-wise value that holds from [at] on. */
class Timed<T>(val at: Long, val value: T)

/**
 * An append-only list in time order, searched by bisection. [upTo] and [all] return views that stay valid as it grows:
 * items below their size never change, and growth allocates a new array. One writer (under the session's lock), any
 * number of readers.
 *
 * Items are expected in time order; one that arrives slightly early (modem clock vs. phone clock) is keyed by the
 * latest time before it, so a search never misses an item already in the list. [insert] is for lists of several sources,
 * some of which tell seconds late.
 */
internal class Track<T>(private val atOf: (T) -> Long) {
    /** The items and their search keys, in arrays with room for more. */
    private class Held(val items: Array<Any?>, val keys: LongArray)

    /*
     * A reader takes [size] before [held], and the arrays once: the writer sets [held] first, so the arrays then hold at
     * least that many items. Taken the other way around, or one array at a time, they may be too short for the size.
     */
    @Volatile
    private var held = Held(arrayOfNulls(16), LongArray(16))

    @Volatile
    var size = 0
        private set

    fun add(item: T) {
        val count = size
        if (count == held.items.size) held = Held(held.items.copyOf(count * 2), held.keys.copyOf(count * 2))
        val now = held
        now.items[count] = item
        now.keys[count] = if (count == 0) atOf(item) else maxOf(atOf(item), now.keys[count - 1])
        size = count + 1
    }

    /** Adds [item] among the others by its time: one that is told late. Lists given out before stay as they are. */
    fun insert(item: T) {
        val at = atOf(item)
        val count = size
        val now = held
        val place = now.count(at, count)
        if (place == count) return add(item)
        val room = if (count == now.items.size) count * 2 else now.items.size
        val placed = Held(arrayOfNulls(room), LongArray(room))
        now.items.copyInto(placed.items, 0, 0, place)
        now.keys.copyInto(placed.keys, 0, 0, place)
        placed.items[place] = item
        placed.keys[place] = at
        now.items.copyInto(placed.items, place + 1, place, count)
        now.keys.copyInto(placed.keys, place + 1, place, count)
        held = placed
        size = count + 1
    }

    /** How many of the first [known] items came at or before [at]. */
    private fun Held.count(at: Long, known: Int): Int {
        var low = 0
        var high = known
        while (low < high) {
            val middle = (low + high) ushr 1
            if (keys[middle] <= at) low = middle + 1 else high = middle
        }
        return low
    }

    /** How many items came at or before [at]. */
    fun count(at: Long): Int {
        val known = size
        return held.count(at, known)
    }

    fun upTo(at: Long): List<T> {
        val known = size
        val now = held
        return View(now.items, now.count(at, known))
    }

    fun all(): List<T> {
        val known = size
        return View(held.items, known)
    }

    /** The last item at or before [at]; null before the first. */
    @Suppress("UNCHECKED_CAST")
    fun last(at: Long): T? {
        val known = size
        val now = held
        val count = now.count(at, known)
        return if (count > 0) now.items[count - 1] as T else null
    }

    @Suppress("UNCHECKED_CAST")
    operator fun get(index: Int): T = held.items[index] as T

    /** The search key of item [index]. */
    fun keyAt(index: Int): Long = held.keys[index]

    private class View<T>(private val items: Array<Any?>, override val size: Int) : AbstractList<T>(), RandomAccess {
        @Suppress("UNCHECKED_CAST")
        override fun get(index: Int): T {
            if (index !in 0 until size) throw IndexOutOfBoundsException("$index of $size")
            return items[index] as T
        }
    }
}
