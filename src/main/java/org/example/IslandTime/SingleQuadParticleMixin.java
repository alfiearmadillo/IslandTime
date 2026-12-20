package org.example.islandtime.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import org.example.islandtime.ParticleFade;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Fades particles near the player by scaling the alpha they are drawn with. See {@link ParticleFade}. */
@Mixin(SingleQuadParticle.class)
public abstract class SingleQuadParticleMixin extends Particle {

    protected SingleQuadParticleMixin() {
        super(null, 0, 0, 0);
    }

    @ModifyArg(
        method = "extractRotatedQuad(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;Lorg/joml/Quaternionf;FFFF)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/util/ARGB;colorFromFloat(FFFF)I"),
        index = 3
    )
    private float islandtime$fadeNearPlayer(float alpha) {
        return alpha * ParticleFade.factor(this.x, this.y, this.z);
    }
}
