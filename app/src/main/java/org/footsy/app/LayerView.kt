package org.footsy.app

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

private const val PATH_VERTEX = """#version 300 es
layout(location=0) in uvec4 line;
layout(location=1) in uvec2 level;
layout(location=2) in uvec4 kind;
uniform vec3 center;
uniform vec2 viewScale;
uniform vec4 rotation;
uniform bool roles;
uniform vec3 ink[32];
out vec3 world;
out float across;
flat out vec3 color;
void main(){
    vec2 a=vec2(line.xy)/256., b=vec2(line.zw)/256.;
    vec2 along=normalize(b-a), side=vec2(-along.y,along.x);
    float w=float(kind.x)/200., h=float(kind.y)/100.;
    int k=gl_VertexID>>1;
    across=(k<2)?-1.:1.;
    bool top=k==1||k==2, end=(gl_VertexID&1)==1;
    world=vec3((end?b+along*w*.8:a-along*w*.8)+side*across*w, float(level.x)/256.-(top?0.:h));
    vec3 p=world-center;
    float c=rotation.x,s=rotation.y,m=rotation.z,n=rotation.w;
    vec2 xy=mat2(c,s,-s,c)*p.xy;
    gl_Position=vec4(viewScale*vec2(xy.x,m*xy.y+n*p.z),(n*xy.y-m*p.z)/1024.,1.);
    color=ink[min(int(roles?kind.w:kind.z),31)];
}
"""
private const val PATH_FRAGMENT = """#version 300 es
precision highp float;
in vec3 world;
in float across;
flat in vec3 color;
uniform float dim;
uniform bool flatView;
out vec4 pixel;
void main(){
    float light=1.;
    // Dark lines between neighboring paths, faded out once a path is only a few pixels wide.
    float blur=fwidth(across);
    float edge=smoothstep(1.-max(.16,blur*1.5),1.,abs(across))*clamp(1.4-blur*1.6,0.,1.);
    if(!flatView){
        vec3 n=normalize(cross(dFdx(world),dFdy(world)));
        light=.58+.42*abs(dot(n,normalize(vec3(-.4,-.6,1.))));
        edge*=.5;
    }
    // Keep black filament visible.
    vec3 lifted=mix(color,vec3(1.),.10*(1.-max(color.r,max(color.g,color.b))));
    pixel=vec4(lifted*light*(1.-.45*edge)*dim,1.);
}
"""
private const val BED_VERTEX = """#version 300 es
uniform vec3 center;
uniform vec2 viewScale;
uniform vec4 rotation;
out vec2 at;
void main(){
    at=vec2((gl_VertexID&1)*256,(gl_VertexID>>1)*256);
    vec3 p=vec3(at,-.02)-center;
    float c=rotation.x,s=rotation.y,m=rotation.z,n=rotation.w;
    vec2 xy=mat2(c,s,-s,c)*p.xy;
    gl_Position=vec4(viewScale*vec2(xy.x,m*xy.y+n*p.z),(n*xy.y-m*p.z)/1024.,1.);
}
"""
private const val BED_FRAGMENT = """#version 300 es
precision highp float;
in vec2 at;
uniform vec3 bed;
uniform vec3 grid;
uniform vec3 mark;
out vec4 pixel;
void main(){
    vec2 cell=abs(fract(at/16.+.5)-.5)*16./max(fwidth(at),vec2(.001));
    vec2 edge=min(at,256.-at);
    pixel=vec4(min(edge.x,edge.y)<1. ? mix(grid,mark,.35) :
        mix(bed,grid,1.-smoothstep(.25,1.,min(cell.x,cell.y))),1.);
}
"""

/** Everything one frame needs. Replaced as a whole by the UI thread. */
internal data class LayerFrame(val layer: Int, val flat: Boolean, val roles: Boolean, val yaw: Float, val tilt: Float,
                               val zoom: Float, val x: Float, val y: Float, val z: Float)

internal class LayerRenderer(private val toolColors: IntArray, private val look: Look = Look(true)) : GLSurfaceView.Renderer {
    @Volatile var frame = LayerFrame(0, false, false, 0f, 0f, 1f, 128f, 128f, 0f)
    @Volatile var paths: LayerPaths? = null
    @Volatile var shell: LayerPaths.Shell? = null
    @Volatile var drawn: (() -> Unit)? = null
    private var program = 0
    private var bed = 0
    private var shellBuffer = 0
    private val slots = IntArray(2)
    private val slotLayer = intArrayOf(-1, -1)
    private var w = 1
    private var h = 1

    private fun link(vertex: String, fragment: String): Int {
        val id = glCreateProgram()
        val status = IntArray(1)
        for ((type, text) in listOf(GL_VERTEX_SHADER to vertex, GL_FRAGMENT_SHADER to fragment)) {
            val s = glCreateShader(type)
            glShaderSource(s, text)
            glCompileShader(s)
            glGetShaderiv(s, GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { glGetShaderInfoLog(s) }
            glAttachShader(id, s)
            glDeleteShader(s)
        }
        glLinkProgram(id)
        glGetProgramiv(id, GL_LINK_STATUS, status, 0)
        check(status[0] != 0) { glGetProgramInfoLog(id) }
        return id
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = link(PATH_VERTEX, PATH_FRAGMENT)
        bed = link(BED_VERTEX, BED_FRAGMENT)
        // A new context starts without buffers.
        shellBuffer = 0
        slotLayer.fill(-1)
        glGenBuffers(2, slots, 0)
        glEnable(GL_DEPTH_TEST)
        glDepthFunc(GL_LEQUAL)
        glClearColor(look.stage.part(0), look.stage.part(1), look.stage.part(2), 1f)
        for (i in 0..2) glVertexAttribDivisor(i, 1)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        w = width.coerceAtLeast(1); h = height.coerceAtLeast(1)
        glViewport(0, 0, w, h)
    }

    private fun camera(id: Int, f: LayerFrame) {
        glUseProgram(id)
        val span = min(w, h) * f.zoom / 150f
        glUniform2f(glGetUniformLocation(id, "viewScale"), span / w, span / h)
        glUniform3f(glGetUniformLocation(id, "center"), f.x, f.y, f.z)
        if (f.flat) glUniform4f(glGetUniformLocation(id, "rotation"), 1f, 0f, 1f, 0f)
        else glUniform4f(glGetUniformLocation(id, "rotation"), cos(f.yaw), sin(f.yaw), cos(f.tilt), sin(f.tilt))
    }

    private fun draw(buffer: Int, count: Int, flat: Boolean) {
        if (count == 0) return
        glBindBuffer(GL_ARRAY_BUFFER, buffer)
        glVertexAttribIPointer(0, 4, GL_UNSIGNED_SHORT, LayerPaths.RECORD, 0)
        glVertexAttribIPointer(1, 2, GL_UNSIGNED_SHORT, LayerPaths.RECORD, 8)
        glVertexAttribIPointer(2, 4, GL_UNSIGNED_BYTE, LayerPaths.RECORD, 12)
        // The flat view needs only the top face of each path.
        if (flat) glDrawArraysInstanced(GL_TRIANGLE_STRIP, 2, 4, count)
        else glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 8, count)
    }

    private fun layer(paths: LayerPaths, index: Int): Int {
        val slot = index and 1
        if (slotLayer[slot] != index) {
            glBindBuffer(GL_ARRAY_BUFFER, slots[slot])
            glBufferData(GL_ARRAY_BUFFER, paths.count(index) * LayerPaths.RECORD, paths.records(index), GL_DYNAMIC_DRAW)
            slotLayer[slot] = index
        }
        return slots[slot]
    }

    override fun onDrawFrame(gl: GL10?) {
        val f = frame
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        camera(bed, f)
        for ((name, color) in listOf("bed" to look.bed, "grid" to look.grid, "mark" to look.accent))
            glUniform3f(glGetUniformLocation(bed, name), color.part(0), color.part(1), color.part(2))
        for (i in 0..2) glDisableVertexAttribArray(i)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        val paths = paths ?: return
        val shell = shell ?: return
        camera(program, f)
        for (i in 0..2) glEnableVertexAttribArray(i)
        val ink = FloatArray(96) { .5f }
        for (i in 0 until 32) {
            val rgb = if (f.roles) LayerPaths.ROLES[i]?.second ?: 0x808080 else toolColors.getOrElse(i) { 0x808080 }
            for (c in 0..2) ink[i * 3 + c] = (rgb shr (16 - 8 * c) and 255) / 255f
        }
        glUniform3fv(glGetUniformLocation(program, "ink"), 32, ink, 0)
        glUniform1i(glGetUniformLocation(program, "roles"), if (f.roles) 1 else 0)
        glUniform1i(glGetUniformLocation(program, "flatView"), if (f.flat) 1 else 0)
        val dim = glGetUniformLocation(program, "dim")
        val index = f.layer.coerceIn(0, paths.layers - 1)
        if (f.flat) {
            if (index > 0) {
                glUniform1f(dim, .32f)
                draw(layer(paths, index - 1), paths.count(index - 1), true)
                glClear(GL_DEPTH_BUFFER_BIT)
            }
        } else {
            if (shellBuffer == 0) {
                shellBuffer = IntArray(1).also { glGenBuffers(1, it, 0) }[0]
                glBindBuffer(GL_ARRAY_BUFFER, shellBuffer)
                glBufferData(GL_ARRAY_BUFFER, shell.data.capacity(), shell.data, GL_STATIC_DRAW)
            }
            glUniform1f(dim, 1f)
            if (index > 0) draw(shellBuffer, shell.ends[index - 1], false)
        }
        glUniform1f(dim, 1f)
        draw(layer(paths, index), paths.count(index), f.flat)
        drawn?.let { drawn = null; it() }
    }
}

/** Pan, pinch and orbit over the sliced paths. */
@SuppressLint("ViewConstructor")
internal class LayerView(context: Context, toolColors: IntArray) : GLSurfaceView(context) {
    private val renderer = LayerRenderer(toolColors, Look.of(context))
    private var paths: LayerPaths? = null
    private var shell: LayerPaths.Shell? = null
    private var yaw = -.35f
    private var tilt = .95f
    private var zoom = 1f
    private var x = 128f
    private var y = 128f
    private var px = 0f
    private var py = 0f
    var layer = 0
        set(value) { field = value; redraw() }
    var roles = false
        set(value) { field = value; redraw() }
    var flat = false
        set(value) { field = value; fit() }

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val old = zoom
            zoom = (zoom * d.scaleFactor).coerceIn(.4f, 80f)
            // Keep the detail under the fingers in place.
            val shift = 300f / min(width, height).coerceAtLeast(1) * (1f / old - 1f / zoom)
            pan((d.focusX - width * .5f) * shift, -(d.focusY - height * .5f) * shift)
            return true
        }
    })

    init {
        pinch.isQuickScaleEnabled = false
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 24, 0)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun show(paths: LayerPaths, shell: LayerPaths.Shell, ready: () -> Unit) {
        this.paths = paths
        this.shell = shell
        renderer.drawn = { post(ready) }
        renderer.shell = shell
        renderer.paths = paths
        layer = paths.layers - 1
        fit()
    }

    fun fit() {
        shell?.let {
            x = (it.left + it.right) / 2
            y = (it.bottom + it.top) / 2
            val tall = if (flat) 0f else paths!!.height(paths!!.layers - 1)
            zoom = ((if (flat) 270f else 200f) / maxOf(it.right - it.left, it.top - it.bottom, tall, 5f)).coerceIn(.8f, 20f)
        }
        redraw()
    }

    /** Moves the view center by a distance measured on screen, in mm. */
    private fun pan(dx: Float, dy: Float) {
        val c = if (flat) 1f else cos(yaw)
        val s = if (flat) 0f else sin(yaw)
        val up = if (flat) dy else dy / cos(tilt).coerceAtLeast(.3f)
        x = (x + c * dx + s * up).coerceIn(0f, 256f)
        y = (y - s * dx + c * up).coerceIn(0f, 256f)
        redraw()
    }

    private fun redraw() {
        val middle = paths?.let { it.height(it.layers - 1) / 2 } ?: 0f
        renderer.frame = LayerFrame(layer, flat, roles, yaw, tilt, zoom, x, y, if (flat) 0f else middle)
        requestRender()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        // Track the middle of the fingers that stay down.
        val lifted = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) event.actionIndex else -1
        val fingers = (0 until event.pointerCount).filter { it != lifted }
        val fx = fingers.map { event.getX(it) }.average().toFloat()
        val fy = fingers.map { event.getY(it) }.average().toFloat()
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            if (flat || fingers.size > 1) {
                val unit = 300f / (min(width, height).coerceAtLeast(1) * zoom)
                pan(-(fx - px) * unit, (fy - py) * unit)
            } else {
                yaw += (fx - px) / width.coerceAtLeast(1) * 5f
                tilt = orbitTilt(tilt, fy - py, height)
                redraw()
            }
        }
        px = fx; py = fy
        return true
    }
}
