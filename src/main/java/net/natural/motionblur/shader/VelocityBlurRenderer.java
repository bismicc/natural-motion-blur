package net.natural.motionblur.shader;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.framegraph.FramePass;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.resource.RenderTargetDescriptor;
import com.mojang.blaze3d.resource.ResourceHandle;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.RenderPipelines;
import net.natural.motionblur.NaturalMotionBlurMod;
import org.joml.Matrix4f;

import java.util.OptionalInt;

/**
 * Renders the velocity based motion blur passes through the Blaze3D frame graph.
 * The passes only use back end neutral APIs, so they run on OpenGL and VulkanMod alike.
 */
public final class VelocityBlurRenderer {

    private static final int UNIFORM_SIZE = ((new Std140SizeCalculator()
            .putMat4f()
            .putMat4f()
            .putMat4f()
            .putMat4f()
            .putVec4()
            .putVec2()
            .putFloat()
            .putInt()
            .putInt()
            .putInt()
            .putInt()
            .putInt()
            .get() + 15) / 16) * 16;

    private static RenderPipeline preEntityPipeline;
    private static RenderPipeline f5Pipeline;
    private static RenderPipeline postRenderPipeline;
    private static RenderPipeline blitPipeline;
    private static MappableRingBuffer uniformBuffer;

    private VelocityBlurRenderer() {
    }

    public static void applyPreEntity(RenderTarget mainTarget, GraphicsResourceAllocator allocator,
                                      CameraState cameraState, float blendFactor, int sampleCount,
                                      int blurProfile) {
        ensureResources();
        renderBlur(mainTarget, allocator, preEntityPipeline, "naturalmotionblur:velocity_pre",
                cameraState, blendFactor, sampleCount, blurProfile);
    }

    public static void applyF5EntityRide(RenderTarget mainTarget, GraphicsResourceAllocator allocator,
                                         CameraState cameraState, float blendFactor, int sampleCount,
                                         int blurProfile) {
        ensureResources();
        renderBlur(mainTarget, allocator, f5Pipeline, "naturalmotionblur:velocity_f5",
                cameraState, blendFactor, sampleCount, blurProfile);
    }

    public static void applyPostRender(RenderTarget mainTarget, GraphicsResourceAllocator allocator,
                                       CameraState cameraState, float blendFactor, int sampleCount,
                                       int blurProfile) {
        ensureResources();
        renderBlur(mainTarget, allocator, postRenderPipeline, "naturalmotionblur:velocity_post",
                cameraState, blendFactor, sampleCount, blurProfile);
    }

    private static void ensureResources() {
        if (preEntityPipeline != null) return;

        preEntityPipeline = createVelocityPipeline("velocity_pre", "velocity_pre");
        f5Pipeline = createVelocityPipeline("velocity_f5", "velocity_f5");
        postRenderPipeline = createVelocityPipeline("velocity_post", "velocity_post");
        blitPipeline = RenderPipeline.builder(RenderPipelines.POST_PROCESSING_SNIPPET)
                .withLocation(NaturalMotionBlurMod.createIdentifier("pipeline/blit"))
                .withVertexShader("core/screenquad")
                .withFragmentShader(NaturalMotionBlurMod.createIdentifier("blit"))
                .withSampler("InSampler")
                .build();
        uniformBuffer = new MappableRingBuffer(() -> "Vulkan Natural Motion Blur velocity blur",
                GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, UNIFORM_SIZE);
    }

    private static RenderPipeline createVelocityPipeline(String name, String fragmentShader) {
        return RenderPipeline.builder(RenderPipelines.POST_PROCESSING_SNIPPET)
                .withLocation(NaturalMotionBlurMod.createIdentifier("pipeline/" + name))
                .withVertexShader("core/screenquad")
                .withFragmentShader(NaturalMotionBlurMod.createIdentifier(fragmentShader))
                .withSampler("MainSampler")
                .withSampler("MainDepthSampler")
                .withUniform("VelocityBlurUniforms", UniformType.UNIFORM_BUFFER)
                .build();
    }

    private static void renderBlur(RenderTarget mainTarget, GraphicsResourceAllocator allocator,
                                   RenderPipeline pipeline, String passName, CameraState cameraState,
                                   float blendFactor, int sampleCount, int blurProfile) {
        int width = mainTarget.width;
        int height = mainTarget.height;
        if (width <= 0 || height <= 0 || allocator == null) return;

        Matrix4f mvInverse = new Matrix4f(cameraState.getMvInverse());
        Matrix4f projInverse = new Matrix4f(cameraState.getProjInverse());
        Matrix4f prevModelView = new Matrix4f(cameraState.getPrevModelView());
        Matrix4f prevProjection = new Matrix4f(cameraState.getPrevProjection());
        float deltaX = cameraState.getDx();
        float deltaY = cameraState.getDy();
        float deltaZ = cameraState.getDz();
        // VulkanMod uses zero to one clip depth and a top left texture origin, OpenGL uses neither
        int zeroToOneDepth = RenderSystem.getDevice().isZZeroToOne() ? 1 : 0;
        int flipTextureY = zeroToOneDepth;

        // VulkanMod only exposes the live main depth texture, its cached view can be null or stale
        GpuTexture depthTexture = mainTarget.getDepthTexture();
        GpuTextureView depthView = depthTexture != null
                ? RenderSystem.getDevice().createTextureView(depthTexture)
                : null;
        if (depthView == null) return;

        try {
            FrameGraphBuilder frame = new FrameGraphBuilder();
            ResourceHandle<RenderTarget> mainHandle = frame.importExternal("main", mainTarget);
            ResourceHandle<RenderTarget> swapHandle = frame.createInternal("naturalmotionblur:swap",
                    new RenderTargetDescriptor(width, height, false, 0));

            FramePass blurPass = frame.addPass(passName);
            blurPass.reads(mainHandle);
            ResourceHandle<RenderTarget> swapOut = blurPass.readsAndWrites(swapHandle);
            blurPass.executes(() -> {
                RenderTarget output = swapOut.get();
                GpuBuffer uniforms = uniformBuffer.currentBuffer();
                writeUniforms(uniforms, mvInverse, projInverse, prevModelView, prevProjection,
                        deltaX, deltaY, deltaZ, width, height, blendFactor, sampleCount,
                        blurProfile, 1, zeroToOneDepth, flipTextureY);

                GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
                GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
                try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                        () -> "Vulkan Natural Motion Blur / " + passName,
                        output.getColorTextureView(), OptionalInt.empty())) {
                    pass.setPipeline(pipeline);
                    pass.setUniform("VelocityBlurUniforms", uniforms);
                    pass.bindTexture("MainSampler", mainTarget.getColorTextureView(), linear);
                    pass.bindTexture("MainDepthSampler", depthView, nearest);
                    pass.draw(0, 3);
                }
                uniformBuffer.rotate();
            });

            FramePass blitPass = frame.addPass("naturalmotionblur:blit");
            blitPass.reads(swapOut);
            ResourceHandle<RenderTarget> mainOut = blitPass.readsAndWrites(mainHandle);
            blitPass.executes(() -> {
                RenderTarget output = mainOut.get();
                GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
                try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                        () -> "Vulkan Natural Motion Blur / blit",
                        output.getColorTextureView(), OptionalInt.empty())) {
                    pass.setPipeline(blitPipeline);
                    pass.bindTexture("InSampler", swapOut.get().getColorTextureView(), nearest);
                    pass.draw(0, 3);
                }
            });

            frame.execute(allocator);
        } finally {
            depthView.close();
        }
    }

    private static void writeUniforms(GpuBuffer buffer, Matrix4f mvInverse, Matrix4f projInverse,
                                      Matrix4f prevModelView, Matrix4f prevProjection,
                                      float deltaX, float deltaY, float deltaZ, int width, int height,
                                      float blendFactor, int sampleCount, int blurProfile, int useDepth,
                                      int zeroToOneDepth, int flipTextureY) {
        try (GpuBuffer.MappedView view = RenderSystem.getDevice().createCommandEncoder()
                .mapBuffer(buffer, false, true)) {
            Std140Builder builder = Std140Builder.intoBuffer(view.data());
            builder.putMat4f(mvInverse)
                    .putMat4f(projInverse)
                    .putMat4f(prevModelView)
                    .putMat4f(prevProjection)
                    .putVec4(deltaX, deltaY, deltaZ, 0.0F)
                    .putVec2(width, height)
                    .putFloat(blendFactor)
                    .putInt(sampleCount)
                    .putInt(blurProfile)
                    .putInt(useDepth)
                    .putInt(zeroToOneDepth)
                    .putInt(flipTextureY);
        }
    }
}
