package org.footsy.app

/** The build items to write and their component resources, including modifiers. [number] is null for every plate. */
internal class PlateSelection(val number: Int?, plates: List<Plate>, layout: Layout, columns: Int) {
    private val placed = sortedMapOf<Int,MutableList<Placement>>()
    /** Where the middle of every model is in the file, without any edit. */
    private val middles = java.util.IdentityHashMap<Placement,Pair<Double,Double>>()
    /** The build items of every object that are needed at least once. */
    val instances: Map<Int,List<Int>>
    val resources = mutableMapOf<String,MutableSet<Int>>()
    /** The plate in the file that [number] was taken from. */
    val from = if (number == null) null else plates.single().from
    private val x = if (from == null) 0.0 else originX(from,columns,layout)
    private val y = if (from == null) 0.0 else originY(from,columns,layout)

    init {
        for (plate in plates) for (model in plate.printing) {
            val source = model.source ?: continue
            middles[model] = model.middleX+originX(plate.from,columns,layout) to model.middleY+originY(plate.from,columns,layout)
            placed.getOrPut(source.obj) { mutableListOf() }.add(model)
            for ((file, ids) in source.resources) resources.getOrPut(file) { mutableSetOf() }.addAll(ids)
        }
        placed.values.forEach { list -> list.sortBy { it.source!!.instance } }
        instances = placed.mapValues { (_, list) -> list.map { it.source!!.instance }.distinct() }
    }

    /** How many models come from one build item. More than one when it was copied on the plate. */
    fun count(obj: Int, original: Int) = placed[obj].orEmpty().count { it.source!!.instance == original }

    /** The number of the new build item, for the [nth] model from an original one. */
    fun index(obj: Int, original: Int, nth: Int = 0): Int =
        placed.getValue(obj).indexOfFirst { it.source!!.instance == original }.also { require(it >= 0) } + nth

    /** Plate position without the offset of the source plate, plus how the model was dragged, turned and resized. */
    fun local(transform: String, obj: Int, instance: Int, nth: Int = 0): String {
        val model = placed.getValue(obj)[index(obj, instance, nth)]
        val dx = model.dx
        val dy = model.dy
        val v = transform.split(" ").toMutableList()
        if (model.turn != 0f || model.size != 1f) {
            // Orca reads the image of each axis, then the position. Everything turns around the middle of the model.
            val angle = Math.toRadians(model.turn.toDouble())
            val a = Math.cos(angle)*model.size
            val b = Math.sin(angle)*model.size
            val (middleX, middleY) = middles.getValue(model)
            for (i in 0..9 step 3) {
                val px = v[i].toDouble() - if (i == 9) middleX else 0.0
                val py = v[i+1].toDouble() - if (i == 9) middleY else 0.0
                v[i] = (a*px-b*py + if (i == 9) middleX-x+dx else 0.0).toString()
                v[i+1] = (b*px+a*py + if (i == 9) middleY-y+dy else 0.0).toString()
                v[i+2] = (v[i+2].toDouble()*model.size).toString()
            }
            return v.joinToString(" ")
        }
        if (x != 0.0 || dx != 0f) v[9] = (v[9].toDouble()-x+dx).toString()
        if (y != 0.0 || dy != 0f) v[10] = (v[10].toDouble()-y+dy).toString()
        return v.joinToString(" ")
    }

    companion object {
        fun originX(number: Int, columns: Int, layout: Layout) = ((number-1)%columns)*layout.width.toDouble()*1.2
        fun originY(number: Int, columns: Int, layout: Layout) = -((number-1)/columns)*layout.depth.toDouble()*1.2
    }
}
