package org.footsy.app

/** The build items to write and their component resources, including modifiers. [number] is null for every plate. */
internal class PlateSelection(val number: Int?, plates: List<Plate>, layout: Layout, columns: Int) {
    val instances = sortedMapOf<Int,MutableList<Int>>()
    val resources = mutableMapOf<String,MutableSet<Int>>()
    /** The plate in the file that [number] was taken from. */
    val from = if (number == null) null else plates.single().from
    private val x = if (from == null) 0.0 else originX(from,columns,layout)
    private val y = if (from == null) 0.0 else originY(from,columns,layout)
    private val shifts = mutableMapOf<Pair<Int,Int>,Pair<Float,Float>>()

    init {
        for (model in plates.flatMap { it.printing }) {
            val source = model.source ?: continue
            instances.getOrPut(source.obj) { mutableListOf() }.add(source.instance)
            for ((file, ids) in source.resources) resources.getOrPut(file) { mutableSetOf() }.addAll(ids)
            if (model.dx != 0f || model.dy != 0f) shifts[source.obj to source.instance] = model.dx to model.dy
        }
        instances.values.forEach { it.sort() }
    }

    fun index(obj: Int, original: Int): Int =
        instances.getValue(obj).indexOf(original).also { require(it >= 0) }

    /** Plate position without the offset of the source plate, plus how far the model was dragged. */
    fun local(transform: String, obj: Int, instance: Int): String {
        val (dx, dy) = shifts[obj to instance] ?: (0f to 0f)
        val v = transform.split(" ").toMutableList()
        if (x != 0.0 || dx != 0f) v[9] = (v[9].toDouble()-x+dx).toString()
        if (y != 0.0 || dy != 0f) v[10] = (v[10].toDouble()-y+dy).toString()
        return v.joinToString(" ")
    }

    companion object {
        fun originX(number: Int, columns: Int, layout: Layout) = ((number-1)%columns)*layout.width.toDouble()*1.2
        fun originY(number: Int, columns: Int, layout: Layout) = -((number-1)/columns)*layout.depth.toDouble()*1.2
    }
}
