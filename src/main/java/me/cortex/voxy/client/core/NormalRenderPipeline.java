package me.cortex.voxy.client.core;

import com.mojang.blaze3d.systems.RenderSystem;
import me.cortex.voxy.client.config.VoxyConfig;
import me.cortex.voxy.client.core.gl.GlFramebuffer;
import me.cortex.voxy.client.core.gl.GlTexture;
import me.cortex.voxy.client.core.rendering.Viewport;
import me.cortex.voxy.client.core.rendering.hierachical.AsyncNodeManager;
import me.cortex.voxy.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;
import me.cortex.voxy.client.core.rendering.hierachical.NodeCleaner;
import me.cortex.voxy.client.core.rendering.util.DepthFramebuffer;
import me.cortex.voxy.client.core.rendering.post.FullscreenBlit;
import me.cortex.voxy.client.core.util.GPUTiming;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.lwjgl.opengl.GL11C.GL_BLEND;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_COMPONENT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11C.GL_NEAREST;
import static org.lwjgl.opengl.GL11C.GL_ONE;
import static org.lwjgl.opengl.GL11C.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11C.GL_RGBA8;
import static org.lwjgl.opengl.GL11C.GL_SRC_ALPHA;
import static org.lwjgl.opengl.GL11C.GL_STENCIL_TEST;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11C.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11C.glDisable;
import static org.lwjgl.opengl.GL11C.glEnable;
import static org.lwjgl.opengl.GL14C.glBlendFuncSeparate;
import static org.lwjgl.opengl.GL20C.glUniform4f;
import static org.lwjgl.opengl.GL30C.*;
import static org.lwjgl.opengl.GL43.GL_DEPTH_STENCIL_TEXTURE_MODE;
import static org.lwjgl.opengl.GL44C.nglClearTexImage;
import static org.lwjgl.opengl.GL45C.glBindTextureUnit;
import static org.lwjgl.opengl.GL45C.glTextureParameterf;

public class NormalRenderPipeline extends AbstractRenderPipeline {
    /** Sizes kept; offscreen views of another size render every frame => one realloc per pass without this. */
    private static final int MAX_TARGETS = 3;
    /**
     * {@code -Dvoxy.auxColour=true} (set by another mod before the pipeline is built): LOD shaders' location 1 ->
     * RGBA16F aux target -> final blit location 1 of the destination framebuffer. Shaders write it only when patched.
     */
    public static final boolean AUX_COLOUR = Boolean.getBoolean("voxy.auxColour");

    private GlTexture colourTex;
    private GlTexture colourSSAOTex;
    private GlTexture auxTex;
    private GlFramebuffer fbSSAO;
    private final DepthFramebuffer unusedFb;
    private final LinkedHashMap<Long, Targets> targets = new LinkedHashMap<>(4, 0.75f, true);

    private static final class Targets {
        final DepthFramebuffer fb;
        final GlTexture colour;
        final GlTexture colourSSAO;
        final GlTexture aux;
        final GlFramebuffer fbSSAO = new GlFramebuffer();

        Targets(int format, int width, int height) {
            this.fb = new DepthFramebuffer(format);
            this.fb.resize(width, height);
            this.colour = new GlTexture().store(GL_RGBA8, 1, width, height);
            this.colourSSAO = new GlTexture().store(GL_RGBA8, 1, width, height);
            this.fb.framebuffer.bind(GL_COLOR_ATTACHMENT0, this.colour).verify();
            this.fbSSAO.bind(this.fb.getDepthAttachmentType(), this.fb.getDepthTex()).bind(GL_COLOR_ATTACHMENT0, this.colourSSAO).verify();
            this.aux = AUX_COLOUR ? new GlTexture().store(GL_RGBA16F, 1, width, height) : null;
            if (this.aux != null) {
                this.fb.framebuffer.bind(GL_COLOR_ATTACHMENT1, this.aux).setDrawBuffers(GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1).verify();
                this.fbSSAO.bind(GL_COLOR_ATTACHMENT1, this.aux).setDrawBuffers(GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1).verify();
                glTextureParameterf(this.aux.id, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
                glTextureParameterf(this.aux.id, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            }
            glTextureParameterf(this.colour.id, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTextureParameterf(this.colour.id, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTextureParameterf(this.colourSSAO.id, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTextureParameterf(this.colourSSAO.id, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTextureParameterf(this.fb.getDepthTex().id, GL_DEPTH_STENCIL_TEXTURE_MODE, GL_DEPTH_COMPONENT);
        }

        void free() {
            this.fbSSAO.free();
            this.fb.free();
            this.colour.free();
            this.colourSSAO.free();
            if (this.aux != null) {
                this.aux.free();
            }
        }
    }

    private final boolean useEnvFog;
    private final FullscreenBlit finalBlit;

    private final SSAO ssao;

    protected NormalRenderPipeline(RenderProperties properties, AsyncNodeManager nodeManager, NodeCleaner nodeCleaner, HierarchicalOcclusionTraverser traversal, BooleanSupplier frexSupplier) {
        super(properties, nodeManager, nodeCleaner, traversal, frexSupplier, false);
        this.unusedFb = this.fb;
        this.useEnvFog = VoxyConfig.CONFIG.useEnvironmentalFog;
        this.finalBlit = new FullscreenBlit(properties, "voxy:post/blit_texture_depth_cutout.frag",
                a->a.defineIf("USE_ENV_FOG", this.useEnvFog).define("EMIT_COLOUR").defineIf("EMIT_AUX", AUX_COLOUR));


        this.ssao = SSAO.createSSAO(properties, VoxyConfig.CONFIG.getSSAOMode());
    }

    @Override
    protected int setup(Viewport<?> viewport, int sourceFB, int srcWidth, int srcHeight) {
        long key = ((long) viewport.width << 32) | viewport.height;
        Targets t = this.targets.get(key);
        if (t == null) {
            t = new Targets(this.unusedFb.getFormat(), viewport.width, viewport.height);
            this.targets.put(key, t);
            if (this.targets.size() > MAX_TARGETS) {
                var eldest = this.targets.entrySet().iterator();
                eldest.next().getValue().free();
                eldest.remove();
            }
        }
        this.fb = t.fb;
        this.colourTex = t.colour;
        this.colourSSAOTex = t.colourSSAO;
        this.auxTex = t.aux;
        if (this.auxTex != null) {
            nglClearTexImage(this.auxTex.id, 0, GL_RGBA, GL_FLOAT, 0L);
        }
        this.fbSSAO = t.fbSSAO;

        this.initDepthStencil(sourceFB, this.fb.framebuffer.id, viewport.width, viewport.height, viewport.width, viewport.height);

        return this.fb.getDepthTex().id;
    }

    @Override
    protected void postOpaquePreTranslucent(Viewport<?> viewport, int sourceFrameBuffer) {
        GPUTiming.INSTANCE.marker("ao");
        this.ssao.computeSSAO(viewport, this.colourSSAOTex, this.colourTex, this.fb.getDepthTex(), sourceFrameBuffer);
        glBindFramebuffer(GL_FRAMEBUFFER, this.fbSSAO.id);
    }

    @Override
    protected void finish(Viewport<?> viewport, int sourceFrameBuffer, int srcWidth, int srcHeight) {
        this.finalBlit.bind();
        var vrs = IGetVoxyRenderSystem.getNullable();
        float fogStart = vrs != null ? vrs.getCapturedFogStart() : RenderSystem.getShaderFogStart();
        float fogEnd   = vrs != null ? vrs.getCapturedFogEnd()   : RenderSystem.getShaderFogEnd();
        float[] fogColor = vrs != null ? vrs.getCapturedFogColor() : RenderSystem.getShaderFogColor();

        float renderDistance = Minecraft.getInstance().gameRenderer.getRenderDistance();
        boolean fogCoversAllRendering = fogEnd < renderDistance;

        if (this.useEnvFog) {
            if (Math.abs(fogEnd - fogStart) > 1) {
                glUniform2f(4, fogStart, fogEnd);
                glUniform4f(5, fogColor[0], fogColor[1], fogColor[2], 1.0f);
                glUniform1i(6, RenderSystem.getShaderFogShape().getIndex());
                glUniform1f(7, VoxyConfig.CONFIG.fogIntensity);
                glUniform1f(8, VoxyConfig.CONFIG.fogDensity);
            } else {
                glUniform2f(4, 0, 0);
                glUniform4f(5, 0, 0, 0, 0);
                glUniform1i(6, 0);
                glUniform1f(7, 0);
                glUniform1f(8, 0);
            }
        }

        glBindTextureUnit(3, this.colourSSAOTex.id);
        if (this.auxTex != null) {
            glBindTextureUnit(4, this.auxTex.id);
        }

        //Do alpha blending
        //Unbelievably jank hack, only blit out to the framebuffer if we are rendering fog
        if (!fogCoversAllRendering) {
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            AbstractRenderPipeline.transformBlitDepth(this.finalBlit, this.fb.getDepthTex().id, sourceFrameBuffer, viewport, new Matrix4f(viewport.vanillaProjection).mul(viewport.modelView));
            glDisable(GL_BLEND);
        } else {
            glDisable(GL_STENCIL_TEST);
            glDisable(GL_DEPTH_TEST);
        }
        //glBlitNamedFramebuffer(this.fbSSAO.id, sourceFrameBuffer, 0,0, viewport.width, viewport.height, 0,0, viewport.width, viewport.height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    }

    @Override
    public void setupAndBindOpaque(Viewport<?> viewport) {
        this.fb.bind();
    }

    @Override
    public void setupAndBindTranslucent(Viewport<?> viewport) {
        glBindFramebuffer(GL_FRAMEBUFFER, this.fbSSAO.id);
    }

    @Override
    public void free() {
        this.finalBlit.delete();
        this.ssao.free();
        this.targets.values().forEach(Targets::free);
        this.targets.clear();
        this.fb = this.unusedFb;
        super.free0();
    }

    @Override
    public void addDebug(List<String> debug) {
        super.addDebug(debug);
        this.ssao.addDebugInfo(debug);
    }
}
