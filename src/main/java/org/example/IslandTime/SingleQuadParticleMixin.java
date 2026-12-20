package org.example.islandtime.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import org.example.islandtime.ParticleFade;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Fades particles near the player by scaling the alpha they are drawn with. See {@link ParticleFade}. */
@Mixin(SingleQuadParticle.class)
public abstract class SingleQuadParticleMixin extends Particle {

    private static final String EXTRACT_QUAD =
        "extractRotatedQuad(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;Lorg/joml/Quaternionf;FFFF)V";

    protected SingleQuadParticleMixin() {
        super(null, 0, 0, 0);
    }

    @Shadow
    protected abstract SingleQuadParticle.Layer getLayer();

    @ModifyArg(
        method = EXTRACT_QUAD,
        at = @At(value = "INVOKE", target = "Lnet/minecraft/util/ARGB;colorFromFloat(FFFF)I"),
        index = 0
    )
    private float islandtime$fadeAlpha(float alpha) {
        return alpha * ParticleFade.factor(this.x, this.y, this.z);
    }

    // Opaque layers ignore alpha, so near particles shrink away instead
    @ModifyArg(
        method = EXTRACT_QUAD,
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;add(Lnet/minecraft/client/particle/SingleQuadParticle$Layer;FFFFFFFFFFFFII)V"
        ),
        index = 8
    )
    private float islandtime$shrinkOpaque(float size) {
        if (this.getLayer().translucent()) return size;
        return size * ParticleFade.factor(this.x, this.y, this.z);
    }
}
