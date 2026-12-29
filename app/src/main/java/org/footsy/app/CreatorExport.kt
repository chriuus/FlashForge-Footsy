package org.footsy.app

import android.content.Context
import android.net.Uri
import android.os.Build
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Retain the URI and a fingerprint only. Never trust a changed provider stream. */
internal class CreatorExport private constructor(
    private val uri: Uri, private val digest: ByteArray, private val index: CreatorArchive.Index?, options: List<Option>,
    val filaments: Filaments, private val usual: JsonObject = JsonObject()
) {
    var options = options
        private set
    /** Strength, brim and supports for every plate of this model. */
    var extras = Extras()
    /** What the file itself asks for, to explain "As in the file". */
    val fileSupports get() = index?.source?.get("enable_support")?.takeIf { it.isJsonPrimitive }?.asString == "1"
    val fileBrim get() = when (index?.source?.get("brim_type")?.takeIf { it.isJsonPrimitive }?.asString) {
        null, "no_brim" -> "none"
        "auto_brim" -> "automatic"
        else -> "on"
    }
    private fun own(key: String) = (index?.source?.get(key) ?: usual[key])?.takeIf { it.isJsonPrimitive }?.asString
    val fileWalls get() = own(Extras.WALL)?.toIntOrNull()
    val fileInfill get() = own(Extras.INFILL)?.removeSuffix("%")?.toDoubleOrNull()?.let { kotlin.math.round(it).toInt() }
    /** Some models in the file have their own value for this setting. */
    fun varies(key: String) = index?.own?.contains(key) == true
    /** One thin wall in a spiral. Orca then ignores walls and infill. */
    val vase get() = own("spiral_mode") == "1"
    /** Plates where a model was turned on or off, so their colors have to be matched again. */
    val stale = sortedSetOf<Int>()
    /** Choices made by hand for a set of colors, so undo brings them back. */
    private val kept = mutableMapOf<Pair<Int?, Set<Int>>, ToolChoice>()

    /** Match the colors of these plates again. Slow, so not for the main thread. [project] must be a frozen copy. */
    fun rematch(project: Project, plates: Set<Int>): List<Option> = list(project) { number ->
        val old = options.firstOrNull { it.plate == number }
        if (old != null && number != null && number !in plates) old else option(index?.on(project), project, number)
    }

    /** Take over new options on the main thread and keep choices made by hand where they still fit. */
    fun apply(next: List<Option>, project: Project, loaded: (Option) -> Map<Int, String>) {
        val before = options.associateBy { it.plate }
        for (fresh in next) {
            val old = before[fresh.plate]
            if (old === fresh || fresh.choice == null) continue
            fresh.arrange(loaded(fresh))
            val was = old?.choice ?: continue
            val byHand = was != old.suggested
            if (byHand) kept[old.plate to was.blends.keys.toSet()] = was
            val ids = fresh.slots.map { it.id }.toSet()
            fresh.choice = kept[fresh.plate to ids] ?: when {
                !byHand -> fresh.choice
                was.blends.keys.containsAll(ids) -> was.copy(blends = was.blends.filterKeys { it in ids })
                fresh.slots.size > 4 -> fresh.fit(was.spools, was.height)
                else -> fresh.choice!!.copy(height = was.height)
            }
        }
        val chosen = selected.plate
        options = next
        selected = next.firstOrNull { it.plate == chosen } ?: next.first()
        towers(project)
    }

    /** Copies get a prime tower exactly when they need several colors, whatever the file says. */
    private fun towers(project: Project) {
        for (plate in project.plates) {
            val option = options.firstOrNull { it.plate == plate.number } ?: options.first().takeIf { project.plates.size == 1 }
            if (option?.choice != null) plate.towered = option.slots.size > 1
        }
    }

    /** [slots] are the source colors this selection needs. [choice] is null when it cannot be prepared. */
    class Option(val plate: Int?, val slots: List<ColorRow>, val message: String, val mixes: Int = 0,
                 var choice: ToolChoice? = null, val areas: Map<Int, Area> = emptyMap(),
                 /** Layer height of the file, and the colors that a gradient needs unmixed. */
                 val height: Double = .2, val plain: Set<Int> = emptySet()) {
        /** Footsy's own suggestion, before any change by hand. */
        var suggested = choice
            private set
        /** The best spools for this model, whatever is on the printer. */
        val ideal = choice
        /** Footsy matched the model to the four spools on the printer. */
        var onPrinter = false
            private set
        /**
         * Follow the spools on the printer instead of the order of the file. A model with more than four colors
         * has to be matched to some set of spools anyway, so four loaded ones are the natural set.
         */
        fun arrange(loaded: Map<Int, String>) {
            onPrinter = ideal != null && slots.size > 4 && loaded.size == 4
            suggested = if (onPrinter) fit(loaded, null) else ideal?.arrange(loaded)
            choice = suggested
        }
        /** The four of these spools that recreate the selection best. */
        fun best(pool: List<String>, layer: Double?) =
            ToolChoice.suggest(slots, areas, layer ?: height, plain, pool = pool).copy(height = layer)
        /** Match every color again, after a change to the spools or the layer height. */
        fun fit(spools: Map<Int, String>, layer: Double?, mix: Boolean = true) =
            ToolChoice.fit(slots, spools, areas, layer ?: height, plain, mix).copy(height = layer)
        fun ranked(row: ColorRow, choice: ToolChoice) =
            ToolChoice.ranked(row.hex, choice.spools, areas[row.id], choice.height ?: height, row.id !in plain)
        val label = (plate?.let { "Plate $it" } ?: "All plates") + when {
            slots.isEmpty() -> " · unavailable"
            slots.size > 4 -> " · ${slots.size} colors on 4 tools"
            else -> " · ${slots.size}/4 tools"
        }
    }
    var selected = options.first()
    val slots get() = selected.slots
    val choice get() = selected.choice
    /** The selection that covers a plate in the 3D view, if it can be prepared. */
    fun covering(plate: Int) = options.firstOrNull { it.plate == plate && it.choice != null }
        ?: options.firstOrNull { it.plate == null && it.choice != null }
    val message get() = selected.message
    companion object {
        private const val ASSET = "creator-target.json"
        internal fun target(context: Context) = context.assets.open(ASSET).bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
        fun available(context: Context) = Build.VERSION.SDK_INT >= 29 &&
            context.assets.list("")?.contains(ASSET) == true

        fun inspect(context: Context, uri: Uri): Pair<Project, CreatorExport?> {
            val sha = MessageDigest.getInstance("SHA-256")
            return requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
                ProjectReader.withSnapshot(DigestInputStream(stream, sha), context.cacheDir) { file ->
                    val p = ProjectReader.inspectFile(file)
                    val export = if (!available(context) || p.plates.isEmpty()) null else {
                        val index = runCatching { ZipFile(file).use { CreatorArchive.index(it,p) } }.getOrNull()
                        val target = target(context)
                        CreatorExport(uri,sha.digest(),index,list(p) { option(index,p,it) },Filaments(target),target.getAsJsonObject("base")).also { it.towers(p) }
                    }
                    p to export
                }
            }
        }

        private fun list(p: Project, option: (Int?) -> Option): List<Option> {
            val all = option(null)
            return buildList {
                if (p.plates.size == 1 || all.slots.size in 1..4) add(all)
                if (p.plates.size > 1) p.plates.forEach { add(option(it.number)) }
            }
        }

        private fun option(index: CreatorArchive.Index?, p: Project, number: Int?): Option = try {
            val height = runCatching { index!!.source["layer_height"].asString.toDouble() }.getOrNull()
                ?.takeIf { it in .05..0.32 }?.coerceAtLeast(ToolChoice.LOWEST) ?: .2
            val plain = p.mixes.filter { it.recipe!!.gradient != null }.flatMap { it.recipe!!.ids }.toSet()
            var areas = emptyMap<Int, Area>()
            val plan = try { requireNotNull(index).plan(number) } catch (e: ToolLimit) {
                if (e.colors.map { it.material }.toSet().size > 1 || e.colors.size > ToolChoice.MOST) throw e
                val plates = p.plates.filter { number == null || it.number == number }
                areas = ToolChoice.surface(p, plates)
                index!!.plan(number, ToolChoice.suggest(e.colors, areas, height, plain))
            }
            val note = when (plan.colors.map { it.material }.toSet().singleOrNull()) {
                "PLA" -> "PLA"
                "PETG" -> "PETG"
                else -> null
            }
            if (note == null) Option(number,emptyList(),"Use one material family per copy, PLA or PETG.")
            else Option(number,plan.colors,note,p.mixes.count { plan.maps(it.id) },plan.choice,areas,height,plain)
        } catch (e: ToolLimit) {
            Option(number,emptyList(),if (e.colors.size > ToolChoice.MOST)
                "Uses ${e.colors.size} colors, too many to combine for the Creator 5’s four tools."
                else "Uses ${e.colors.size} colors in different materials. Only colors of one material can be combined.")
        } catch (e: NothingToPrint) {
            Option(number,emptyList(),e.message + " Turn a model back on in the plate view" +
                if (number == null && p.plates.size > 1) ", or choose a single plate." else ".")
        } catch (e: OffBed) {
            Option(number,emptyList(),e.message!!)
        } catch (_: Exception) {
            Option(number,emptyList(),"Check the plate bounds and filament assignments.")
        }
    }

    data class Saved(val location: Uri, val summary: String)

    /** Build a sanitized copy in private storage. Saving and slicing share this one path. */
    internal fun convert(context: Context, project: Project, choice: ToolChoice, plate: Int?,
                         directory: File, profiles: Map<Int, Filaments.Profile> = emptyMap(), extras: Extras = this.extras): CreatorArchive.Result {
        val sha = MessageDigest.getInstance("SHA-256")
        return requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
            ProjectReader.withSnapshot(DigestInputStream(stream, sha), directory) { input ->
                require(sha.digest().contentEquals(digest)) { "The original file changed. Open it again." }
                CreatorArchive.rebuild(input,project,target(context),directory,choice,plate,profiles,extras)
            }
        }
    }

    fun save(context: Context, project: Project, choice: ToolChoice, plate: Int? = selected.plate,
             profiles: Map<Int, Filaments.Profile> = emptyMap(), extras: Extras = this.extras): Saved {
        Downloads.require()
        val result = convert(context, project, choice, plate, context.cacheDir, profiles, extras)
        try {
            val name = "Creator5-" + (plate?.let { "Plate-$it-" } ?: "") + System.currentTimeMillis() + ".3mf"
            val output = Downloads.save(context, name, "model/3mf") { out ->
                result.file.inputStream().use { check(it.copyTo(out) == result.file.length()) }
            }
            return Saved(output, (listOf("Saved in Downloads/Footsy\n$name") + result.notes).joinToString("\n"))
        } finally {
            result.file.delete()
        }
    }
}
