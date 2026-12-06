package com.example.client;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.UUID;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;

public class PopChamsRenderer {
    // ===== 設定（ここを書き換えてビルドし直すと変わります）=====
    private static final boolean IGNORE_SELF = false;      // true にすると自分のポップは出さない
    private static final boolean ONLY_ONE = false;         // true にすると1人につき残像は1個
    private static final double RENDER_TIME = 1.0;         // 表示時間（秒）
    private static final float Y_PER_SECOND = 0.75f;       // 1秒あたり上に動く量
    private static final float SCALE_PER_SECOND = -0.25f;  // 1秒あたりの拡大縮小
    private static final boolean FADE_OUT = true;          // だんだん薄くする
    private static final float R = 1f, G = 1f, B = 1f;     // 色（0〜1）
    private static final float ALPHA = 0.5f;               // 最初の濃さ（0〜1）
    // ======================================================

    private record Ghost(UUID id, double x, double y, double z, float yaw, long start) {}

    private static final List<Ghost> ghosts = new ArrayList<>();

    private static final RenderPipeline PIPELINE = RenderPipelines.register(
        RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath("totemchames", "pipeline/pop_box"))
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST) // 壁越しに見える
            .build()
    );

    private static final ByteBufferBuilder allocator = new ByteBufferBuilder(RenderType.SMALL_BUFFER_SIZE);
    private static BufferBuilder buffer;
    private static MappableRingBuffer vertexBuffer;

    private static final Vector4f COLOR_MODULATOR = new Vector4f(1f, 1f, 1f, 1f);
    private static final Vector3f MODEL_OFFSET = new Vector3f();
    private static final Matrix4f TEXTURE_MATRIX = new Matrix4f();

    // 1ピクセル = 1/16ブロック、プレイヤーモデルの縮尺 0.9375 をかけた値
    private static final float K = 0.9375f / 16f;

    public static void init() {
        WorldRenderEvents.BEFORE_TRANSLUCENT.register(PopChamsRenderer::render);
    }

    public static void add(Player player) {
        Minecraft mc = Minecraft.getInstance();
        if (IGNORE_SELF && player == mc.player) return;
        if (ONLY_ONE) ghosts.removeIf(g -> g.id().equals(player.getUUID()));
        ghosts.add(new Ghost(player.getUUID(), player.getX(), player.getY(), player.getZ(),
            player.getYRot(), System.currentTimeMillis()));
    }

    private static void render(WorldRenderContext context) {
        long now = System.currentTimeMillis();
        long durationMs = (long) (RENDER_TIME * 1000);
        ghosts.removeIf(g -> now - g.start() > durationMs);
        if (ghosts.isEmpty()) return;

        PoseStack matrices = context.matrices();
        Vec3 camera = context.worldState().cameraRenderState.pos;

        buffer = new BufferBuilder(allocator, PIPELINE.getVertexFormatMode(), PIPELINE.getVertexFormat());

        for (Ghost g : ghosts) {
            float seconds = (now - g.start()) / 1000f;
            float t = (now - g.start()) / (float) durationMs; // 0 -> 1
            float alpha = FADE_OUT ? ALPHA * (1f - t) : ALPHA;
            float scale = Math.max(0.05f, 1f + SCALE_PER_SECOND * seconds);

            matrices.pushPose();
            matrices.translate(g.x() - camera.x, g.y() + Y_PER_SECOND * seconds - camera.y, g.z() - camera.z);
            matrices.mulPose(Axis.YP.rotationDegrees(180f - g.yaw()));
            matrices.scale(scale, scale, scale);

            Matrix4fc m = matrices.last().pose();
            // 足（左右）
            box(m, -4, 0, -2, 4, 12, 2, alpha);
            box(m, 0, 0, -2, 4, 12, 2, alpha);
            // 胴体
            box(m, -4, 12, -2, 4, 12, 2, alpha);
            // 腕（左右）
            box(m, -8, 12, -2, 4, 12, 2, alpha);
            box(m, 4, 12, -2, 4, 12, 2, alpha);
            // 頭
            box(m, -4, 24, -4, 8, 8, 8, alpha);

            matrices.popPose();
        }

        drawBuffer(Minecraft.getInstance());
    }

    // x, y, z は箱の下の角、w, h, d はサイズ（すべて1/16ブロック単位）
    private static void box(Matrix4fc m, float x, float y, float z, float w, float h, float d, float a) {
        float minX = x * K, minY = y * K, minZ = z * K;
        float maxX = (x + w) * K, maxY = (y + h) * K, maxZ = (z + d) * K;
        BufferBuilder b = buffer;

        b.addVertex(m, minX, minY, maxZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, minY, maxZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, maxY, maxZ).setColor(R, G, B, a);
        b.addVertex(m, minX, maxY, maxZ).setColor(R, G, B, a);

        b.addVertex(m, maxX, minY, minZ).setColor(R, G, B, a);
        b.addVertex(m, minX, minY, minZ).setColor(R, G, B, a);
        b.addVertex(m, minX, maxY, minZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, maxY, minZ).setColor(R, G, B, a);

        b.addVertex(m, minX, minY, minZ).setColor(R, G, B, a);
        b.addVertex(m, minX, minY, maxZ).setColor(R, G, B, a);
        b.addVertex(m, minX, maxY, maxZ).setColor(R, G, B, a);
        b.addVertex(m, minX, maxY, minZ).setColor(R, G, B, a);

        b.addVertex(m, maxX, minY, maxZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, minY, minZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, maxY, minZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, maxY, maxZ).setColor(R, G, B, a);

        b.addVertex(m, minX, maxY, maxZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, maxY, maxZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, maxY, minZ).setColor(R, G, B, a);
        b.addVertex(m, minX, maxY, minZ).setColor(R, G, B, a);

        b.addVertex(m, minX, minY, minZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, minY, minZ).setColor(R, G, B, a);
        b.addVertex(m, maxX, minY, maxZ).setColor(R, G, B, a);
        b.addVertex(m, minX, minY, maxZ).setColor(R, G, B, a);
    }

    private static void drawBuffer(Minecraft client) {
        MeshData builtBuffer = buffer.buildOrThrow();
        MeshData.DrawState drawParameters = builtBuffer.drawState();
        VertexFormat format = drawParameters.format();

        GpuBuffer vertices = upload(drawParameters, format, builtBuffer);
        draw(client, builtBuffer, drawParameters, vertices);

        vertexBuffer.rotate();
        buffer = null;
    }

    private static GpuBuffer upload(MeshData.DrawState drawParameters, VertexFormat format, MeshData builtBuffer) {
        int vertexBufferSize = drawParameters.vertexCount() * format.getVertexSize();

        if (vertexBuffer == null || vertexBuffer.size() < vertexBufferSize) {
            if (vertexBuffer != null) vertexBuffer.close();
            vertexBuffer = new MappableRingBuffer(() -> "totemchames pop buffer", GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_MAP_WRITE, vertexBufferSize);
        }

        CommandEncoder commandEncoder = RenderSystem.getDevice().createCommandEncoder();
        try (GpuBuffer.MappedView mappedView = commandEncoder.mapBuffer(vertexBuffer.currentBuffer().slice(0, builtBuffer.vertexBuffer().remaining()), false, true)) {
            MemoryUtil.memCopy(builtBuffer.vertexBuffer(), mappedView.data());
        }
        return vertexBuffer.currentBuffer();
    }

    private static void draw(Minecraft client, MeshData builtBuffer, MeshData.DrawState drawParameters, GpuBuffer vertices) {
        builtBuffer.sortQuads(allocator, RenderSystem.getProjectionType().vertexSorting());
        GpuBuffer indices = PIPELINE.getVertexFormat().uploadImmediateIndexBuffer(builtBuffer.indexBuffer());
        VertexFormat.IndexType indexType = builtBuffer.drawState().indexType();

        GpuBufferSlice dynamicTransforms = RenderSystem.getDynamicUniforms()
            .writeTransform(RenderSystem.getModelViewMatrix(), COLOR_MODULATOR, MODEL_OFFSET, TEXTURE_MATRIX);

        try (RenderPass renderPass = RenderSystem.getDevice()
            .createCommandEncoder()
            .createRenderPass(() -> "totemchames pop rendering", client.getMainRenderTarget().getColorTextureView(), OptionalInt.empty(), client.getMainRenderTarget().getDepthTextureView(), OptionalDouble.empty())) {
            renderPass.setPipeline(PIPELINE);
            RenderSystem.bindDefaultUniforms(renderPass);
            renderPass.setUniform("DynamicTransforms", dynamicTransforms);
            renderPass.setVertexBuffer(0, vertices);
            renderPass.setIndexBuffer(indices, indexType);
            renderPass.drawIndexed(0, 0, drawParameters.indexCount(), 1);
        }

        builtBuffer.close();
    }
}
