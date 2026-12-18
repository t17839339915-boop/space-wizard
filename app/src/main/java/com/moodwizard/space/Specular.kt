package com.moodwizard.space

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.util.Log
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pre-filtered luminance of the three virtual worlds. It is sampled only along reflected rays. No
 * passthrough buffer, screenshot or camera session is opened here.
 */
private object SpecularProbe {
    private val bitmap by lazy {
        val data = Magic.app.assets.open("specular.luma").use { it.readBytes() }
        require(data.size == 512 * 768)
        val pixels =
            IntArray(data.size) { (0xff shl 24) or ((data[it].toInt() and 255) * 0x010101) }
        Bitmap.createBitmap(pixels, 512, 768, Bitmap.Config.ARGB_8888)
    }

    fun sampler() =
        BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.CLAMP).apply {
            setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        }
}

/** One instance per rounded surface. Only uniforms change between frames. */
internal class Specular
private constructor(
    private val w: Float,
    private val h: Float,
    private val r: Float,
    private val size: Float,
    private val small: Boolean,
    private val primary: Boolean,
    private val active: Boolean,
) {
    private val shader =
        RuntimeShader(GLASS_SHADER).apply {
            setInputShader("environment", SpecularProbe.sampler())
            setFloatUniform("bounds", w, h, r, size)
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = this@Specular.shader }
    private var failed = false

    fun render(
        scope: DrawScope,
        pose: GlassMotion,
        depth: Float,
        heading: Float,
        shore: Float,
        forest: Float,
    ): Boolean {
        if (failed) return false
        return try {
            val canvas = scope.drawContext.canvas.nativeCanvas
            if (!canvas.isHardwareAccelerated) {
                failed = true
                if (software.compareAndSet(false, true))
                    Log.i("MoodWizard", "Glass: path highlights on software canvas")
                return false
            }
            shader.setFloatUniform("gaze", pose.x, pose.y, pose.roll, pose.elapsed)
            shader.setFloatUniform("light", pose.delayedX, pose.delayedY, heading, shore)
            shader.setFloatUniform("touch", pose.handX, pose.handY, pose.handEnergy, forest)
            shader.setFloatUniform(
                "finish",
                depth,
                if (small) 1f else 0f,
                if (primary) 1f else 0f,
                if (active) 1f else 0f,
            )
            canvas.drawRoundRect(0f, 0f, w, h, r, r, paint)
            if (drawn.compareAndSet(false, true))
                Log.i("MoodWizard", "Glass: reflected-ray shader active")
            true
        } catch (e: RuntimeException) {
            failed = true
            problem(e)
            false
        }
    }

    companion object {
        private val drawn = AtomicBoolean()
        private val software = AtomicBoolean()
        private val broken = AtomicBoolean()

        private fun problem(e: RuntimeException) {
            if (broken.compareAndSet(false, true))
                Log.w("MoodWizard", "Glass shader fallback: " + e.message?.take(320))
        }

        fun create(
            width: Float,
            height: Float,
            radius: Float,
            density: Float,
            small: Boolean,
            primary: Boolean,
            active: Boolean,
        ): Specular? {
            if (broken.get() || width <= 0f || height <= 0f) return null
            return try {
                Specular(width, height, radius, density, small, primary, active)
            } catch (e: RuntimeException) {
                problem(e)
                null
            } catch (e: LinkageError) {
                broken.set(true)
                Log.w("MoodWizard", "Glass: canvas fallback")
                null
            }
        }
    }
}

// The face is a gently crowned lens with a steep bevel. The second sample is offset
// along the normal for an internal reflection. Return premultiplied colour for HWUI.
internal const val GLASS_SHADER =
    """
uniform shader environment;
uniform float4 bounds;
uniform float4 gaze;
uniform float4 light;
uniform float4 touch;
uniform float4 finish;

float peak(float d, float width) {
    float k=d/width;
    return 1.0/(1.0+k*k);
}

float envLuma(float3 ray) {
    float u=0.5+atan(ray.x,-ray.z)*0.15915494-light.z;
    float v=clamp(0.5+asin(clamp(ray.y,-0.999,0.999))*0.31830989,0.006,0.994);
    float2 tex=float2(u*512.0,v*256.0);
    float island=float(environment.eval(tex).r);
    float coast=float(environment.eval(tex+float2(0.0,256.0)).r);
    float forest=float(environment.eval(tex+float2(0.0,512.0)).r);
    return mix(island,coast,light.w)+(forest-island)*touch.w;
}

half4 main(float2 frag) {
    float2 extent=bounds.xy*0.5;
    float2 pos=frag-extent;
    float2 uv=pos/extent;
    float radius=bounds.z;
    float2 q=abs(pos)-extent+radius;
    float2 outp=max(q,float2(0.0));
    float corner=length(outp);
    float inset=radius-corner-min(max(q.x,q.y),0.0);
    float2 n2=corner>0.001 ? outp/corner : (q.x>q.y ? float2(1.0,0.0) : float2(0.0,1.0));
    n2*=sign(pos);
    float dk=finish.x;
    float small=finish.y;
    float focus=finish.w;
    float edgeWidth=min(radius*0.61,bounds.w*mix(14.0,9.0,small));
    float s=clamp(1.0-inset/edgeWidth,0.0,1.0);
    float bevel=s*s*(2.0-s);
    float rim=peak(inset-bounds.w*0.92,bounds.w*0.82);
    float inner=peak(inset-edgeWidth*0.73,bounds.w*1.7);

    float time=gaze.w;
    float2 motion=float2(-gaze.x*0.48,gaze.y*0.31);
    float2 innerMotion=float2(-light.x*0.35,light.y*0.20);
    float2 travel=float2(0.128*sin(time*0.71)+0.036*sin(time*1.19),0.058*cos(time*0.49));
    float2 crown=uv*float2(0.13,0.078);
    float2 tilt=crown+n2*(1.28*bevel)+float2(uv.y,-uv.x)*gaze.z*0.112;
    float3 normal=normalize(float3(tilt,1.0));
    float3 view=normalize(float3(motion-uv*float2(.18,.05),1.0));
    float3 ray=reflect(-view,normal);
    float fresnel=0.042+0.958*pow(max(0.0,1.0-dot(view,normal)),5.0);

    // Two elongated light sources and the soft return from the opposite edge.
    float shear=0.32+0.34*gaze.z;
    float line=ray.x+shear*ray.y+travel.x+0.052*sin(4.0*ray.y+time*.45);
    float key=peak(line+.22,.049)+.30*peak(line+.144,.014);
    float fill=peak(line-.405,.086);
    float ribbon=peak(ray.y-.24*ray.x+.34+travel.y,.073);
    float shine=key*.21+fill*.14+ribbon*.16;
    float returnLine=uv.x*.58+uv.y*.106-innerMotion.x+travel.x+.45*bevel*n2.x;
    float bounce=peak(returnLine-.32,.046)*.085+peak(returnLine+.24,.018)*.043;
    float env=envLuma(ray);
    float sheen=mix(shine+bounce,shine*.64+bounce+env*.25,dk);

    // A moving specular point rolls around the rounded silhouette, followed by
    // a wider glancing reflection on the far lip.
    float phi=time*.64+1.65*gaze.x-.90*gaze.y+gaze.z*1.3;
    float2 lamp=float2(cos(phi),sin(phi));
    float2 guide=normalize(n2*.58+uv*.81);
    float alpha=max(dot(guide,lamp),0.0);
    float beta=max(dot(guide,-lamp),0.0);
    float hot=pow(alpha,25.0)+.76*pow(beta,14.0);
    float spec=pow(alpha,168.0)+.73*pow(beta,86.0);
    float side=dot(n2,normalize(float2(-.58+motion.x,-.74+motion.y)));
    float sideGlow=side*side;
    float lip=peak(s-.51,.145);
    float totalReflection=.15*sideGlow+.59*hot+.23*spec+.44*fresnel;
    float bevelMask=smoothstep(0.0,.22,s);
    float glints=(rim*(.19+.67*hot+.38*spec)+lip*(.08+.33*hot+.23*spec))*bevelMask;
    float focusLine=inner*(.028+.135*hot+.13*spec)*smoothstep(0.0,.13,s);
    float2 delta=ray.xy-touch.xy;
    float finger=touch.z*peak(length(delta),.068)*(.2+.45*s);
    float wash=mix(.022,.015,small)+.012*finish.z;
    float white=wash+sheen*(1.02+.04*small)+finger+glints+focusLine
        +bevel*totalReflection+.083*focus;
    float dark=.057*dk+.008*small+.21*peak(s-.27,.19)*(.52+.48*(1.0-hot))*bevelMask
        +.16*peak(s-.81,.105)+.058*peak(line-.21,.087);
    // Limit absorption in the clear centre, retaining the wide dynamic range of the bevel.
    float core=1.0-smoothstep(0.0,.32,s);
    float ink=white/(1.0+.36*white*white);
    ink=mix(ink,min(ink,.19+.07*focus),core);
    dark=mix(dark,min(dark,.11),core);
    float opacity=ink+clamp(dark,0.0,.57)*(1.0-ink);
    return half4(ink,ink,ink,opacity);
}
"""
