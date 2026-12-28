package org.footsy.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

private const val VERTEX = """#version 300 es
layout(location=0) in vec4 vertex;
layout(location=1) in vec4 endpoint;
uniform bool section;
uniform vec2 pixelSize;
uniform vec2 pan;
uniform vec2 delta;
uniform vec3 pose;
uniform vec2 viewScale;
uniform vec4 rotation;
out vec3 world;
flat out int slot;
void main(){
    mat2 lie = mat2(pose.x,pose.y,-pose.y,pose.x);
    world = vec3(lie*vertex.xy/64. + delta, vertex.z/64.*pose.z);
    slot = int(vertex.w);
    vec3 p = world-vec3(128.,128.,0.);
    p.xy += pan;
    if(section){
        vec2 travel = lie*(endpoint.xy - vertex.xy)/64.;
        vec2 along = normalize(travel);
        vec2 across = vec2(-along.y,along.x);
        float side = (gl_VertexID % 2 == 0) ? -1. : 1.;
        bool endPoint = gl_VertexID >= 2;
        vec2 offset = across*side + along*(endPoint ? .3 : -.3);
        gl_Position = vec4(viewScale*(p.xy+(endPoint ? travel : vec2(0.))) + pixelSize*offset,0.,1.);
        return;
    }
    float c=rotation.x, s=rotation.y;
    vec2 xy=mat2(c,s,-s,c)*p.xy;
    float a=rotation.z, b=rotation.w;
    gl_Position = vec4(viewScale*vec2(xy.x,a*xy.y+b*p.z), (b*xy.y-a*p.z)/1024.,1.);
}
"""
private const val FRAGMENT = """#version 300 es
precision highp float;
in vec3 world;
flat in int slot;
uniform sampler2D palette;
uniform float cutoff;
uniform vec3 heights;
uniform bool section;
uniform bool off;
uniform vec3 bed;
uniform vec3 grid;
uniform vec3 mark;
out vec4 pixel;
void main(){
    if(slot == -1){
        vec2 cell=abs(fract(world.xy/16.+.5)-.5)*16./max(fwidth(world.xy),vec2(.001));
        float line=1.-smoothstep(.25,1.,min(cell.x,cell.y));
        vec2 edge=min(world.xy,256.-world.xy);
        pixel=vec4(min(edge.x,edge.y)<1.0 ? mix(grid,mark,.35) : mix(bed,grid,line),1.);
        return;
    }
    if(slot < -1){
        pixel = slot == -2 ? vec4(mark,1.) : vec4(1.,.68,.31,1.);
        return;
    }
    float light=1.;
    if(!section) {
        vec3 n = normalize(cross(dFdx(world),dFdy(world)));
        light=.61+.44*max(0.,dot(n,normalize(vec3(-.4,-.6,1.))));
    }
    if(world.z>cutoff) discard;
    if(off) {
        if(mod(gl_FragCoord.x+gl_FragCoord.y,14.)<7.) discard;
        pixel=vec4(vec3(.55,.62,.64)*light,1.);
        return;
    }
    bool perPart = texelFetch(palette,ivec2(slot,0),0).a > .5;
    float z = perPart ? (world.z-heights.x)/max(.001,heights.y-heights.x) : world.z/max(.001,heights.z);
    int level = int(255.*clamp(z,0.,1.)+.5);
    vec3 ink=slot==0 ? vec3(1.,.65,.19) : texelFetch(palette,ivec2(slot,level),0).rgb;
    pixel=vec4(ink*light+vec3(.018),1.);
}
"""

internal data class Piece(val mesh: Mesh?,val pose: Pose = Pose(),val tower: Bounds? = null,
                          val off: Boolean = false,val marked: Bounds? = null)
internal data class Frame(val parts: List<Piece>,val yaw: Float,val tilt: Float,val zoom: Float,val cut: Float,
                          val plane: Float? = null,val panX: Float = 0f,val panY: Float = 0f,
                          val walls: Boolean = false,val passes: Int? = null)

/** [bare] leaves out the bed and keeps the background clear. */
internal class BedRenderer(val project: Project, private val bare: Boolean = false, private val look: Look = Look(true)) : GLSurfaceView.Renderer {
    @Volatile var frame = Frame(emptyList(),0f,0f,1f,512f)
    /** Colors as they will print. Set from the UI thread. */
    @Volatile var rows = project.rows
    private var painted: List<ColorRow>? = null
    private var program = 0
    private var simple = 0
    private var bufferedParts: List<Piece>? = null
    private val buffers = java.util.IdentityHashMap<Mesh,Int>()
    private data class Lines(val buffer: Int, val count: Int, val loops: Int)
    /** Copies of another size are cut at another height of the same mesh. */
    private data class Cut(val mesh: Mesh, val size: Float)
    private val sections = HashMap<Cut,Lines>()
    private val Piece.cut get() = Cut(mesh!!,pose.size)
    private var lastPlane: Float? = null
    private var lastWalls = false
    private var lastPasses: Int? = null
    private val lineStorage by lazy { ByteBuffer.allocateDirect(4*1024*1024).order(ByteOrder.nativeOrder()) }
    var reportSection: ((Int) -> Unit)? = null
    private val boxVertices = ByteBuffer.allocateDirect(36*8).order(ByteOrder.nativeOrder())
    @Volatile var firstDraw: (() -> Unit)? = null
    private var w = 1
    private var h = 1
    private fun shader(type: Int, text: String): Int {
        val id = glCreateShader(type)
        glShaderSource(id,text)
        glCompileShader(id)
        val status = IntArray(1)
        glGetShaderiv(id,GL_COMPILE_STATUS,status,0)
        check(status[0] != 0) { glGetShaderInfoLog(id) }
        return id
    }
    private fun buffer(): Int = IntArray(1).also { glGenBuffers(1,it,0) }[0]
    private fun uniform(name: String) = glGetUniformLocation(program,name)
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = glCreateProgram()
        for (s in listOf(shader(GL_VERTEX_SHADER,VERTEX),shader(GL_FRAGMENT_SHADER,FRAGMENT))) {
            glAttachShader(program,s); glDeleteShader(s)
        }
        glLinkProgram(program)
        val status = IntArray(1)
        glGetProgramiv(program,GL_LINK_STATUS,status,0)
        check(status[0] != 0) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        glEnable(GL_DEPTH_TEST)
        if (bare) glClearColor(0f,0f,0f,0f) else glClearColor(look.stage.part(0),look.stage.part(1),look.stage.part(2),1f)
        buffers.clear()
        sections.clear()
        lastPlane = null
        simple = buffer()
        val texture = IntArray(1)
        glGenTextures(1,texture,0)
        glBindTexture(GL_TEXTURE_2D,texture[0])
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST)
        painted = null
        glEnableVertexAttribArray(0)
    }
    private fun palette(rows: List<ColorRow>) {
        painted = rows
        val colors = ByteBuffer.allocateDirect(512*256*4)
        val rgb = rows.map { Color.parseColor(it.hex.take(7)) }
        rows.forEach { row ->
            val ramp = row.recipe?.gradient
            val weights = ramp?.weights()
            val a = if (ramp == null) rgb[row.id-1] else rgb[row.recipe.ids[0]-1]
            val b = if (ramp == null) a else rgb[row.recipe.ids[1]-1]
            for (z in 0..255) {
                colors.position((512*z+row.id)*4)
                val w = weights?.get(z) ?: 1.0
                fun channel(x: Int,y: Int) = (x*w+y*(1-w)).roundToInt().toByte()
                colors.put(channel(Color.red(a),Color.red(b)))
                    .put(channel(Color.green(a),Color.green(b)))
                    .put(channel(Color.blue(a),Color.blue(b)))
                    .put(if (ramp?.perPart==true) -1 else 0)
            }
        }
        colors.position(0)
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,512,256,0,GL_RGBA,GL_UNSIGNED_BYTE,colors)
    }
    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        w = width.coerceAtLeast(1); h = height.coerceAtLeast(1)
        glViewport(0,0,w,h)
    }
    private fun place(pose: Pose) {
        glUniform2f(uniform("delta"),pose.x,pose.y)
        glUniform3f(uniform("pose"),pose.a,pose.b,pose.size)
    }
    private fun draw(vertices: Int, pose: Pose = Pose()) {
        place(pose)
        glVertexAttribPointer(0,4,GL_SHORT,false,8,0)
        glDrawArrays(GL_TRIANGLES,0,vertices)
    }
    private fun box(b: Bounds, tag: Int) {
        val v = boxVertices
        v.clear()
        fun point(i: Int) {
            val x = if ((i and 1)==0) b.l else b.r
            val y = if ((i and 2)==0) b.b else b.t
            val z = if ((i and 4)==0) 0f else b.height
            v.putShort((x*64).toInt().toShort()).putShort((y*64).toInt().toShort())
                .putShort((z*64).toInt().toShort()).putShort(tag.toShort())
        }
        fun quad(a:Int,c:Int,d:Int,e:Int) { point(a);point(c);point(d);point(d);point(e);point(a) }
        quad(4,5,7,6)
        if (tag == 0) {
            quad(0,1,5,4); quad(1,3,7,5); quad(3,2,6,7); quad(2,0,4,6)
        }
        val bytes = v.position()
        v.position(0)
        glBindBuffer(GL_ARRAY_BUFFER,simple)
        glBufferData(GL_ARRAY_BUFFER,bytes,v,GL_STREAM_DRAW)
        draw(bytes/8)
    }
    /** A frame on the bed around a selected model. */
    private fun outline(b: Bounds) {
        val z = .3f
        for (strip in listOf(Bounds(b.l-2.4f,b.b-2.4f,b.r+2.4f,b.b-.8f,z),Bounds(b.l-2.4f,b.t+.8f,b.r+2.4f,b.t+2.4f,z),
            Bounds(b.l-2.4f,b.b-.8f,b.l-.8f,b.t+.8f,z),Bounds(b.r+.8f,b.b-.8f,b.r+2.4f,b.t+.8f,z))) box(strip,-2)
    }
    private fun prepareSection(f: Frame, z: Float): Int {
        val pieces = f.parts.filter { it.mesh != null }
        val cuts = pieces.map { it.cut }.toSet()
        if (lastPlane != z || lastWalls != f.walls || lastPasses != f.passes || cuts != sections.keys) {
            for (lines in sections.values) glDeleteBuffers(1,intArrayOf(lines.buffer),0)
            sections.clear()
            lastPlane = z
            lastWalls = f.walls
            lastPasses = f.passes
            var total = 0
            for (cut in cuts) {
                val (mesh, size) = cut
                val stats = IntArray(1)
                val count = if (f.walls) {
                    val insets = project.layout.walls?.let { w -> f.passes?.let { w.copy(passes = it) } ?: w }?.insets(project.layout,z,mesh.bounds.height*size) ?: return -3
                    // The mesh keeps the size of the file, so measure in its own millimeters.
                    if (size != 1f) for (i in insets.indices) insets[i] /= size
                    mesh.topology?.walls(z/size,insets,lineStorage,stats) ?: -1
                } else Geometry.section(mesh.data,z/size,lineStorage)
                if (count < 0 || total + count > 131072) {
                    lastPlane = null
                    return if (count < 0) count else -1
                }
                total += count
                val id = buffer()
                glBindBuffer(GL_ARRAY_BUFFER,id)
                if (count > 0) glBufferData(GL_ARRAY_BUFFER,count*32,lineStorage,GL_DYNAMIC_DRAW)
                sections[cut] = Lines(id,count,stats[0])
            }
        }
        return pieces.sumOf { sections.getValue(it.cut).let { lines -> if (f.walls) lines.loops else lines.count } }
    }
    private fun drawSection(piece: Piece) {
        val lines = sections.getValue(piece.cut)
        if (lines.count == 0) return
        glBindBuffer(GL_ARRAY_BUFFER,lines.buffer)
        place(piece.pose)
        glVertexAttribPointer(0,4,GL_FLOAT,false,32,0)
        glVertexAttribPointer(1,4,GL_FLOAT,false,32,16)
        glDrawArraysInstanced(GL_TRIANGLE_STRIP,0,4,lines.count)
    }
    override fun onDrawFrame(gl: GL10?) {
        val f = frame
        rows.let { if (it !== painted) palette(it) }
        if (f.parts !== bufferedParts) {
            // Release the previous plate's GPU buffers when switching plates.
            val current = f.parts.mapNotNull { it.mesh }.toHashSet()
            val entries = buffers.entries.iterator()
            while (entries.hasNext()) {
                val entry = entries.next()
                if (entry.key !in current) {
                    glDeleteBuffers(1,intArrayOf(entry.value),0)
                    entries.remove()
                }
            }
            bufferedParts = f.parts
        }
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        val span = min(w,h)*f.zoom/150f
        glUniform2f(uniform("viewScale"),span/w,span/h)
        glUniform2f(uniform("pan"),f.panX,f.panY)
        glUniform1i(uniform("section"),0)
        glUniform4f(uniform("rotation"),cos(f.yaw),sin(f.yaw),cos(f.tilt),sin(f.tilt))
        glUniform1f(uniform("cutoff"),f.cut)
        for ((name, color) in listOf("bed" to look.bed,"grid" to look.grid,"mark" to look.accent))
            glUniform3f(uniform(name),color.part(0),color.part(1),color.part(2))
        if (!bare) box(Bounds(0f,0f,256f,256f,-.2f),-1)
        if (f.plane != null) {
            val count = prepareSection(f,f.plane)
            if (frame === f) reportSection?.invoke(count)
            if (count < 0) return
            glUniform1i(uniform("section"),1)
            val thickness = if (f.walls) (span*.10f).coerceIn(1.5f,6f)
                else (min(w,h)*.005f).coerceIn(3f,9f)
            glUniform2f(uniform("pixelSize"),thickness/w,thickness/h)
            glEnableVertexAttribArray(1)
            glVertexAttribDivisor(0,1)
            glVertexAttribDivisor(1,1)
            glDisable(GL_DEPTH_TEST)
        }
        val height = f.parts.maxOfOrNull { (it.mesh?.bounds?.height ?: 0f)*it.pose.size } ?: 0f
        glUniform1i(uniform("off"),0)
        if (f.plane == null) f.parts.mapNotNull { it.marked }.distinct().forEach(::outline)
        for (piece in f.parts) {
            val mesh = piece.mesh
            glUniform1i(uniform("off"),if (piece.off) 1 else 0)
            if (mesh != null) {
                glUniform3f(uniform("heights"),mesh.floor*piece.pose.size,mesh.bounds.height*piece.pose.size,height)
                if (f.plane != null) { drawSection(piece); continue }
                val id = buffers.getOrPut(mesh) {
                    val b = buffer()
                    glBindBuffer(GL_ARRAY_BUFFER,b)
                    glBufferData(GL_ARRAY_BUFFER,mesh.data.capacity(),mesh.data,GL_STATIC_DRAW)
                    b
                }
                glBindBuffer(GL_ARRAY_BUFFER,id)
                draw(mesh.data.capacity()/8,piece.pose)
            } else if (f.plane == null) piece.tower?.let { box(it,0) }
        }
        if (f.plane != null) {
            glVertexAttribDivisor(0,0)
            glVertexAttribDivisor(1,0)
            glDisableVertexAttribArray(1)
            glEnable(GL_DEPTH_TEST)
        }
        if (f.parts.isNotEmpty()) firstDraw?.let {
            firstDraw = null
            it()
        }
    }
}

/** Red, green or blue of a color, from 0 to 1. */
internal fun Int.part(i: Int) = (this shr (16-8*i) and 255)/255f

internal fun orbitTilt(current: Float, dragY: Float, height: Int) =
    (current - dragY / height.coerceAtLeast(1) * 3f).coerceIn(0f, 1.54f)

@SuppressLint("ViewConstructor")
class PlateView(context: Context, project: Project, private val change: (String) -> Unit) : GLSurfaceView(context) {
    private val renderer = BedRenderer(project,look = Look.of(context))
    fun whenReady(action: () -> Unit) {
        renderer.firstDraw = { post { action() } }
    }
    fun paint(rows: List<ColorRow>) {
        if (renderer.rows == rows) return
        renderer.rows = rows
        requestRender()
    }
    private var yaw = -.35f
    private var tilt = .65f
    private var zoom = .85f
    private var cut = 512f
    private var plane: Float? = null
    private var walls = false
    private var passes: Int? = null
    private var panX = 0f
    private var panY = 0f
    fun onSectionResult(receive: (Int) -> Unit) {
        renderer.reportSection = { count ->
            val requested = renderer.frame
            post { if (plane!=null && renderer.frame === requested) receive(count) }
        }
    }
    /** [count] replaces the number of walls in the file. */
    fun sectionAt(z: Float, previewWalls: Boolean, count: Int? = null) {
        passes = count
        if (plane == null) {
            moving = false
            yaw = 0f; tilt = 0f; zoom = 1f; cut = 512f; panX = 0f; panY = 0f
        }
        if (previewWalls && !walls && zoom == 1f && panX == 0f && panY == 0f) {
            val boxes = plate.objects.map { it.bounds }
            val x0 = boxes.minOf { it.l }; val x1 = boxes.maxOf { it.r }
            val y0 = boxes.minOf { it.b }; val y1 = boxes.maxOf { it.t }
            zoom = (260f/max(x1-x0,y1-y0).coerceAtLeast(1f)).coerceIn(1f,16f)
            panX = 128f-(x0+x1)/2f
            panY = 128f-(y0+y1)/2f
        }
        plane = z
        walls = previewWalls
        redraw()
    }
    private var px = 0f
    private var py = 0f
    var moving = false
        private set
    var plate = project.plates.first()
        private set
    /** Models that the next edit applies to. */
    var picked = emptySet<Placement>()
        private set
    /** Called after a selection or layout change. */
    var onEdit: (() -> Unit)? = null
    private var touched: Placement? = null
    private var before: Arrangement? = null
    private var downX = 0f
    private var downY = 0f
    private var single = false
    private var loose = false
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    fun pick(items: Set<Placement>) {
        picked = items
        redraw()
        onEdit?.invoke()
    }
    /** The smallest model under the finger, so a small one next to a large one can be reached. */
    private fun at(x: Float, y: Float, unit: Float): Placement? {
        val px = 128f + (x-width/2f)*unit
        val py = 128f - (y-height/2f)*unit
        val near = 8f*resources.displayMetrics.density*unit
        fun hit(b: Bounds, by: Float) = px in b.l-by..b.r+by && py in b.b-by..b.t+by
        fun best(by: Float) = plate.visible.filter { hit(it.bounds,by) }.minByOrNull { with(it.bounds) { (r-l)*(t-b) } }
        return best(0f) ?: best(near)
    }
    private fun finishDrag() {
        before?.let {
            plate.record(it)
            before = null
            // A model that was only dragged does not join the next selection by surprise.
            if (loose) pick(emptySet()) else onEdit?.invoke()
        }
        loose = false
        touched = null
    }
    private val taps = GestureDetector(context,object: GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (plane == null) return false
            if (zoom >= 10f) {
                zoom = 1f; panX = 0f; panY = 0f
            } else {
                val unit = 300f/(min(width,height).coerceAtLeast(1)*zoom)
                panX = (panX - (e.x-width*.5f)*unit).coerceIn(-128f,128f)
                panY = (panY + (e.y-height*.5f)*unit).coerceIn(-128f,128f)
                zoom = 16f
            }
            redraw()
            return true
        }
    })
    private val scale = ScaleGestureDetector(context,object: ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val old = zoom
            zoom = (zoom*detector.scaleFactor).coerceIn(.45f,if (plane==null) 4f else 32f)
            if (plane != null) {
                // Keep the detail under the pinch center in view at high magnification.
                val scaleChange = 300f/min(width,height).coerceAtLeast(1)*(1f/zoom-1f/old)
                panX = (panX + (detector.focusX-width*.5f)*scaleChange).coerceIn(-128f,128f)
                panY = (panY - (detector.focusY-height*.5f)*scaleChange).coerceIn(-128f,128f)
            }
            redraw()
            return true
        }
    })
    init {
        scale.isQuickScaleEnabled = false
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8,8,8,0,24,0)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        redraw()
    }
    fun switch(target: Plate, move: Boolean) {
        plane = null; walls = false; panX = 0f; panY = 0f
        finishDrag()
        plate = target
        moving = move
        picked = emptySet()
        yaw = if (move) 0f else -.35f
        tilt = if (move) 0f else .65f
        zoom = if (move) 1f else .85f
        if (!move) frameModels()
        redraw()
    }
    /** Start close to the models that print, not to the empty plate around them. */
    private fun frameModels() {
        val boxes = plate.printing.ifEmpty { plate.objects }.map { it.bounds }
        val l = boxes.minOf { it.l }; val r = boxes.maxOf { it.r }
        val b = boxes.minOf { it.b }; val t = boxes.maxOf { it.t }
        val tall = boxes.maxOf { it.height }
        zoom = (150f/(sqrt((r-l)*(r-l)+(t-b)*(t-b)+tall*tall)*.5f*1.45f).coerceAtLeast(1f)).coerceIn(.85f,4f)
        // Aim at the middle of their height as well, for the angle at the start.
        val up = tan(tilt)*tall*.5f
        panX = 128f-(l+r)/2f - sin(yaw)*up
        panY = 128f-(b+t)/2f - cos(yaw)*up
    }
    fun redraw() {
        // Undo can take a selected copy away.
        if (picked.any { it.gone }) picked = picked.filterTo(mutableSetOf()) { !it.gone }
        val pieces = plate.visible.flatMap { obj ->
            val mark = obj.bounds.takeIf { obj in picked }
            if (obj.tower) listOf(Piece(null,tower = obj.bounds,marked = mark))
            else if (plane != null && !obj.on) emptyList()
            else obj.parts.map { Piece(it,obj.pose,null,!obj.on,mark) }
        }
        renderer.frame = Frame(pieces,yaw,tilt,zoom,cut,plane,panX,panY,walls,passes)
        requestRender()
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (plane != null) taps.onTouchEvent(event)
        scale.onTouchEvent(event)
        val unit = 300f/(min(width,height)*zoom)
        if (event.pointerCount > 1) {
            finishDrag()
            single = false
            val survivor = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.actionIndex == 0) 1 else 0
            px = event.getX(survivor); py = event.getY(survivor)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                single = true
                downX = event.x; downY = event.y
                touched = if (moving) at(event.x,event.y,unit) else null
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x-px; val dy = event.y-py
                if (plane != null) {
                    panX = (panX + dx*unit).coerceIn(-128f,128f)
                    panY = (panY - dy*unit).coerceIn(-128f,128f)
                } else if (moving) {
                    val target = touched
                    if (single && target != null) {
                        if (before == null && hypot(event.x-downX,event.y-downY) > slop) {
                            // Dragging a model outside the selection moves only that model.
                            if (target !in picked) { picked = setOf(target); loose = true }
                            before = plate.arrangement()
                            onEdit?.invoke()
                        }
                        before?.let {
                            plate.drag(picked,it,(event.x-downX)*unit,-(event.y-downY)*unit)
                            val what = if (picked.size > 1) "${picked.size} selected" else if (target.tower) "Tower" else "Model"
                            change("$what   X %.1f   Y %.1f mm".format(target.bounds.l,target.bounds.b))
                        }
                    }
                } else {
                    yaw += dx/width*5f
                    tilt = orbitTilt(tilt,dy,height)
                }
                redraw()
            }
            MotionEvent.ACTION_CANCEL -> finishDrag()
            MotionEvent.ACTION_UP -> {
                val tap = moving && single && before == null && hypot(event.x-downX,event.y-downY) <= slop
                val target = touched
                finishDrag()
                if (tap) pick(when (target) {
                    null -> emptySet()
                    in picked -> picked - target
                    else -> picked + target
                })
            }
        }
        px = event.x; py = event.y
        return true
    }
}
