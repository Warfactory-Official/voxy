package me.cortex.voxy.client.core.rendering;

import me.cortex.voxy.client.core.util.IrisUtil;
import me.cortex.voxy.client.mixin.minecraft.AccessorMinecraft;
import me.cortex.voxy.commonImpl.VoxyCommon;
import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.vivecraft.api.client.VRRenderingAPI;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import static org.vivecraft.api.client.data.RenderPass.VANILLA;

public class ViewportSelector <T extends Viewport<?>> {
    public static final boolean VIVECRAFT_INSTALLED = VoxyCommon.getPlatformUtil().isModLoaded("vivecraft");
    /** Per-framebuffer viewport unused this long => freed. */
    private static final long IDLE_NANOS = 10_000_000_000L;

    private final Supplier<T> creator;
    private final T defaultViewport;
    private final Map<Object, T> extraViewports = new HashMap<>();//TODO should maybe be a weak hashmap with value cleanup queue thing?
    /**
     * Draw framebuffer -> viewport: one per camera (offscreen views render the level into their own framebuffer).
     * Shared => per-frame HiZ / bounding-depth realloc on size change + temporal visibility of the other camera.
     * Main target by id => {@link #defaultViewport}. First-seen FORBIDDEN: feed may render first; resize renews the id.
     */
    private final Map<Integer, T> byFramebuffer = new HashMap<>();
    private final Map<Integer, Long> lastUse = new HashMap<>();
    private long lastSweep;

    public ViewportSelector(Supplier<T> viewportCreator) {
        this.creator = viewportCreator;
        this.defaultViewport = viewportCreator.get();
    }

    private T getOrCreate(Object holder) {
        return this.extraViewports.computeIfAbsent(holder, a->this.creator.get());
    }

    private T getVivecraftViewport() {
        var pass = VRRenderingAPI.instance().getCurrentRenderPass();
        if (pass == null || pass == VANILLA) {
            return null;
        }
        return this.getOrCreate(pass);
    }

    private T getFramebufferViewport() {
        int fb = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        if (fb == ((AccessorMinecraft) Minecraft.getInstance()).voxy$mainRenderTarget().frameBufferId) {
            return this.defaultViewport;
        }
        long now = System.nanoTime();
        this.lastUse.put(fb, now);
        T viewport = this.byFramebuffer.computeIfAbsent(fb, a -> this.creator.get());
        if (now - this.lastSweep > IDLE_NANOS) {
            this.lastSweep = now;
            this.byFramebuffer.entrySet().removeIf(e -> {
                if (now - this.lastUse.get(e.getKey()) < IDLE_NANOS) {
                    return false;
                }
                e.getValue().delete();
                this.lastUse.remove(e.getKey());
                return true;
            });
        }
        return viewport;
    }

    private static final Object IRIS_SHADOW_OBJECT = new Object();
    public T getViewport() {
        T viewport = null;
        if (viewport == null && VIVECRAFT_INSTALLED) {
            viewport = getVivecraftViewport();
        }

        if (viewport == null && IrisUtil.irisShadowActive()) {
            viewport = this.getOrCreate(IRIS_SHADOW_OBJECT);
        }

        if (viewport == null) {
            // Shader pack: the pipeline binds its own framebuffers between setup and later lookups.
            viewport = IrisUtil.irisShaderPackEnabled() ? this.defaultViewport : this.getFramebufferViewport();
        }
        return viewport;
    }

    public void free() {
        this.defaultViewport.delete();
        this.extraViewports.values().forEach(Viewport::delete);
        this.extraViewports.clear();
        this.byFramebuffer.values().forEach(Viewport::delete);
        this.byFramebuffer.clear();
        this.lastUse.clear();
    }
}
