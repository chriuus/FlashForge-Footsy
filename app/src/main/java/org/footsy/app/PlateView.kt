package org.footsy.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

private const val VERTEX = """#version 300 es
layout(location=0) in vec4 vertex;
uniform vec3 delta;
uniform vec2 viewScale;
uniform vec4 rotation;
out vec3 world;
flat out int slot;
void main(){
    world = vertex.xyz/64.0 + delta;
    slot = int(vertex.w);
    vec3 p = world-vec3(128.,128.,0.);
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
out vec4 pixel;
void main(){
    if(slot == -1){
        vec2 grid=abs(fract(world.xy/16.+.5)-.5)*16./max(fwidth(world.xy),vec2(.001));
        float line=1.-smoothstep(.25,1.,min(grid.x,grid.y));
        vec2 edge=min(world.xy,256.-world.xy);
        pixel=vec4(min(edge.x,edge.y)<1.0 ? vec3(.29,.70,.66) :
            mix(vec3(.12,.21,.245),vec3(.24,.36,.39),line),1.);
        return;
    }
    vec3 n = normalize(cross(dFdx(world),dFdy(world)));
    float light=.61+.44*max(0.,dot(n,normalize(vec3(-.4,-.6,1.))));
    if(world.z>cutoff) discard;
    bool perPart = texelFetch(palette,ivec2(slot,0),0).a > .5;
    float z = perPart ? (world.z-heights.x)/max(.001,heights.y-heights.x) : world.z/max(.001,heights.z);
    int level = int(255.*clamp(z,0.,1.)+.5);
    vec3 ink=slot==0 ? vec3(1.,.65,.19) : texelFetch(palette,ivec2(slot,level),0).rgb;
    pixel=vec4(ink*light+vec3(.018),1.);
}
"""

internal data class Piece(val mesh: Mesh?,val dx: Float,val dy: Float,val tower: Bounds?)
internal data class Frame(val parts: List<Piece>,val yaw: Float,val tilt: Float,val zoom: Float,val cut: Float)

internal class BedRenderer(val project: Project) : GLSurfaceView.Renderer {
    @Volatile var frame = Frame(emptyList(),0f,0f,1f,512f)
    private var program = 0
    private var simple = 0
    private val buffers = java.util.IdentityHashMap<Mesh,Int>()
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
        glClearColor(.055f,.106f,.125f,1f)
        buffers.clear()
        simple = buffer()
        val colors = ByteBuffer.allocateDirect(512*256*4)
        val rgb = project.rows.map { Color.parseColor(it.hex.take(7)) }
        project.rows.forEach { row ->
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
        val texture = IntArray(1)
        glGenTextures(1,texture,0)
        glBindTexture(GL_TEXTURE_2D,texture[0])
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST)
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,512,256,0,GL_RGBA,GL_UNSIGNED_BYTE,colors)
        glEnableVertexAttribArray(0)
    }
    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        w = width.coerceAtLeast(1); h = height.coerceAtLeast(1)
        glViewport(0,0,w,h)
    }
    private fun draw(vertices: Int, x: Float = 0f, y: Float = 0f) {
        glUniform3f(uniform("delta"),x,y,0f)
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
    override fun onDrawFrame(gl: GL10?) {
        val f = frame
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        val span = min(w,h)*f.zoom/150f
        glUniform2f(uniform("viewScale"),span/w,span/h)
        glUniform4f(uniform("rotation"),cos(f.yaw),sin(f.yaw),cos(f.tilt),sin(f.tilt))
        glUniform1f(uniform("cutoff"),f.cut)
        box(Bounds(0f,0f,256f,256f,-.2f),-1)
        val height = f.parts.maxOfOrNull { it.mesh?.bounds?.height ?: 0f } ?: 0f
        for (piece in f.parts) {
            val mesh = piece.mesh
            if (mesh != null) {
                glUniform3f(uniform("heights"),mesh.floor,mesh.bounds.height,height)
                val id = buffers.getOrPut(mesh) {
                    val b = buffer()
                    glBindBuffer(GL_ARRAY_BUFFER,b)
                    glBufferData(GL_ARRAY_BUFFER,mesh.data.capacity(),mesh.data,GL_STATIC_DRAW)
                    b
                }
                glBindBuffer(GL_ARRAY_BUFFER,id)
                draw(mesh.data.capacity()/8,piece.dx,piece.dy)
            } else piece.tower?.let { box(it,0) }
        }
        if (f.parts.isNotEmpty()) firstDraw?.let {
            firstDraw = null
            it()
        }
    }
}

internal fun orbitTilt(current: Float, dragY: Float, height: Int) =
    (current - dragY / height.coerceAtLeast(1) * 3f).coerceIn(0f, 1.54f)

@SuppressLint("ViewConstructor")
class PlateView(context: Context, project: Project, private val change: (String) -> Unit) : GLSurfaceView(context) {
    private val renderer = BedRenderer(project)
    fun whenReady(action: () -> Unit) {
        renderer.firstDraw = { post { action() } }
    }
    private var yaw = -.35f
    private var tilt = .65f
    private var zoom = .85f
    private var cut = 512f
    private var px = 0f
    private var py = 0f
    var moving = false
        private set
    var plate = project.plates.first()
        private set
    private var selected: Placement? = null
    private val scale = ScaleGestureDetector(context,object: ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoom = (zoom*detector.scaleFactor).coerceIn(.45f,4f)
            redraw()
            return true
        }
    })
    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8,8,8,0,24,0)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        redraw()
    }
    fun switch(target: Plate, move: Boolean) {
        plate = target
        moving = move
        selected = null
        yaw = if (move) 0f else -.35f
        tilt = if (move) 0f else .65f
        zoom = if (move) 1f else .85f
        redraw()
    }
    fun clip(percent: Int) {
        cut = if (percent == 100) 512f else plate.objects.maxOf { it.initial.height }*percent/100
        redraw()
    }
    fun redraw() {
        val pieces = plate.visible.flatMap { obj ->
            if (obj.tower) listOf(Piece(null,0f,0f,obj.bounds))
            else obj.parts.map { Piece(it,obj.dx,obj.dy,null) }
        }
        renderer.frame = Frame(pieces,yaw,tilt,zoom,cut)
        requestRender()
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scale.onTouchEvent(event)
        val unit = 300f/(min(width,height)*zoom)
        if (event.pointerCount > 1) {
            selected = null
            val survivor = if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.actionIndex == 0) 1 else 0
            px = event.getX(survivor); py = event.getY(survivor)
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (moving) {
                    val x = 128f + (event.x-width/2f)*unit
                    val y = 128f - (event.y-height/2f)*unit
                    selected = plate.visible.lastOrNull {
                        val b = it.bounds
                        x in b.l..b.r && y in b.b..b.t
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x-px; val dy = event.y-py
                if (moving) {
                    selected?.let {
                        it.move(dx*unit,-dy*unit)
                        change((if (it.tower) "Tower" else "Model") + "   X %.1f   Y %.1f mm".format(it.bounds.l,it.bounds.b))
                    }
                } else {
                    yaw += dx/width*5f
                    tilt = orbitTilt(tilt,dy,height)
                }
                redraw()
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> selected = null
        }
        px = event.x; py = event.y
        return true
    }
}
