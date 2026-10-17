package me.cortex.voxy.client.mixin.minecraft;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Minecraft.class)
public interface AccessorMinecraft {
    /** Field, not {@code getMainRenderTarget()}: WFLib returns the feed target from it inside a feed pass. */
    @Accessor("mainRenderTarget")
    RenderTarget voxy$mainRenderTarget();
}
