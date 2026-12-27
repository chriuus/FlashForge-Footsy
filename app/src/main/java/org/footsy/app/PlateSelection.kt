package org.footsy.app

/** Source build instances and their transitive component resources, including modifiers. */
internal class PlateSelection(val number: Int, columns: Int, layout: Layout) {
    val instances = mutableMapOf<Int,MutableList<Int>>()
    val resources = mutableMapOf<String,MutableSet<Int>>()
    val x = ((number-1)%columns)*layout.width.toDouble()*1.2
    val y = -((number-1)/columns)*layout.depth.toDouble()*1.2

    fun index(obj: Int, original: Int): Int =
        instances.getValue(obj).indexOf(original).also { require(it >= 0) }

    fun local(transform: String): String {
        val v = transform.split(" ").toMutableList()
        if (x != 0.0) v[9] = (v[9].toDouble()-x).toString()
        if (y != 0.0) v[10] = (v[10].toDouble()-y).toString()
        return v.joinToString(" ")
    }
}
