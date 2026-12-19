package com.fibvisuals.scene;

import com.fibvisuals.FibVisuals;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;

import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Lightweight zero-server virtual block world for Stage 3 3D main menu scenes.
 * Supports both built-in handcrafted presets and vanilla Structure Block (.nbt) files.
 */
public final class VirtualSceneWorld implements BlockAndTintGetter {
    private final Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();

    public void clear() {
        blocks.clear();
    }

    public void setBlock(int x, int y, int z, BlockState state) {
        if (state == null || state.isAir()) {
            blocks.remove(new BlockPos(x, y, z));
        } else {
            blocks.put(new BlockPos(x, y, z), state);
        }
    }

    public Map<BlockPos, BlockState> getBlocks() {
        return Collections.unmodifiableMap(blocks);
    }

    /**
     * Loads a vanilla Minecraft Structure Block .nbt file centered around X/Z = 0, Y = 0.
     */
    public boolean loadStructureNbt(ResourceManager rm, ResourceLocation nbtLocation) {
        if (rm == null || nbtLocation == null) return false;
        Optional<Resource> res = rm.getResource(nbtLocation);
        if (res.isEmpty()) return false;

        try (InputStream is = res.get().open()) {
            CompoundTag root = NbtIo.readCompressed(is);
            ListTag paletteTag = root.getList("palette", Tag.TAG_COMPOUND);
            ListTag blocksTag = root.getList("blocks", Tag.TAG_COMPOUND);
            ListTag sizeTag = root.getList("size", Tag.TAG_INT);

            int sizeX = sizeTag.size() >= 3 ? sizeTag.getInt(0) : 0;
            int sizeZ = sizeTag.size() >= 3 ? sizeTag.getInt(2) : 0;
            int offsetX = -sizeX / 2;
            int offsetZ = -sizeZ / 2;

            BlockState[] palette = new BlockState[paletteTag.size()];
            for (int i = 0; i < paletteTag.size(); i++) {
                palette[i] = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), paletteTag.getCompound(i));
            }

            blocks.clear();
            for (int i = 0; i < blocksTag.size(); i++) {
                CompoundTag b = blocksTag.getCompound(i);
                int stateIdx = b.getInt("state");
                if (stateIdx < 0 || stateIdx >= palette.length) continue;
                BlockState st = palette[stateIdx];
                if (st.isAir()) continue;
                ListTag posTag = b.getList("pos", Tag.TAG_INT);
                if (posTag.size() < 3) continue;
                setBlock(posTag.getInt(0) + offsetX, posTag.getInt(1), posTag.getInt(2) + offsetZ, st);
            }
            FibVisuals.LOGGER.info("Loaded 3D menu structure {} ({} blocks)", nbtLocation, blocks.size());
            return !blocks.isEmpty();
        } catch (Exception e) {
            FibVisuals.LOGGER.warn("Failed to load 3D menu structure {}: {}", nbtLocation, e.toString());
            return false;
        }
    }

    /**
     * Populates the default atmospheric night Campfire Outpost scene.
     * Campfire at (0, 1, 0); player sits on spruce log at (1, 1, -1) facing the fire & camera.
     */
    public void buildCampfireOutpostPreset() {
        blocks.clear();

        // 1. Irregular organic ground clearing (y = 0)
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                double dist = Math.hypot(x, z);
                if (dist > 5.3) continue;
                int hash = Math.floorMod(x * 73856093 ^ z * 19349663, 100);
                BlockState ground;
                if (dist < 1.8) {
                    ground = hash < 55 ? Blocks.COARSE_DIRT.defaultBlockState() : Blocks.COBBLESTONE.defaultBlockState();
                } else if (dist < 3.4) {
                    if (hash < 35) ground = Blocks.PODZOL.defaultBlockState();
                    else if (hash < 65) ground = Blocks.COARSE_DIRT.defaultBlockState();
                    else if (hash < 82) ground = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
                    else ground = Blocks.DIRT.defaultBlockState();
                } else {
                    if (hash < 40) ground = Blocks.PODZOL.defaultBlockState();
                    else if (hash < 70) ground = Blocks.DEEPSLATE.defaultBlockState();
                    else ground = Blocks.MOSS_BLOCK.defaultBlockState();
                }
                setBlock(x, 0, z, ground);
            }
        }

        // 2. Central lit campfire & stone fire-ring accents
        setBlock(0, 1, 0, Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
        setBlock(-1, 1, 0, Blocks.MOSSY_COBBLESTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
        setBlock(0, 1, 1, Blocks.COBBLESTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));

        // 3. Player's sitting log bench (spruce log along X/Z near the fire)
        BlockState logX = Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        BlockState spruceLogX = Blocks.SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        setBlock(1, 1, -1, logX);
        setBlock(2, 1, -1, spruceLogX);

        // 4. Supply crates / camp barrels & lantern post on the right-back flank
        setBlock(3, 1, 0, Blocks.BARREL.defaultBlockState());
        setBlock(3, 1, -1, Blocks.BARREL.defaultBlockState());
        setBlock(3, 2, -1, Blocks.LANTERN.defaultBlockState());

        // 5. Ruined quarantine perimeter wall & spruce trees in the dark backdrop (z = -3..-4)
        setBlock(-2, 1, -3, Blocks.MOSSY_STONE_BRICKS.defaultBlockState());
        setBlock(-2, 2, -3, Blocks.CRACKED_STONE_BRICKS.defaultBlockState());
        setBlock(-1, 1, -3, Blocks.STONE_BRICKS.defaultBlockState());
        setBlock(-1, 2, -3, Blocks.STONE_BRICK_WALL.defaultBlockState());
        setBlock(0, 1, -3, Blocks.MOSSY_COBBLESTONE.defaultBlockState());
        setBlock(-3, 1, -2, Blocks.CRACKED_STONE_BRICKS.defaultBlockState());
        setBlock(-3, 2, -2, Blocks.STONE_BRICK_WALL.defaultBlockState());
        setBlock(-3, 3, -2, Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));

        // Dark spruce trunks framing the silhouette
        for (int y = 1; y <= 4; y++) {
            setBlock(4, y, -3, Blocks.SPRUCE_LOG.defaultBlockState());
            setBlock(-4, y, -3, Blocks.DARK_OAK_LOG.defaultBlockState());
        }
        setBlock(4, 4, -2, Blocks.SPRUCE_LEAVES.defaultBlockState());
        setBlock(3, 4, -3, Blocks.SPRUCE_LEAVES.defaultBlockState());
        setBlock(-4, 4, -2, Blocks.DARK_OAK_LEAVES.defaultBlockState());

        // 6. Subtle FIB fungal overgrowth accents (crimson fungus & crimson roots in outer shadows)
        setBlock(-2, 1, -2, Blocks.CRIMSON_FUNGUS.defaultBlockState());
        setBlock(2, 1, -3, Blocks.CRIMSON_ROOTS.defaultBlockState());
        setBlock(-3, 1, 1, Blocks.FERN.defaultBlockState());
        setBlock(2, 1, 2, Blocks.CRIMSON_FUNGUS.defaultBlockState());
        setBlock(-1, 1, -2, Blocks.FERN.defaultBlockState());
    }

    /**
     * Populates the alternate Quarantine Checkpoint Bunker scene.
     */
    public void buildQuarantineBunkerPreset() {
        blocks.clear();

        // Deepslate tile & concrete floor
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                if (Math.hypot(x, z) > 5.3) continue;
                int hash = Math.floorMod(x * 31 + z * 17, 10);
                BlockState floor = hash < 5
                        ? Blocks.DEEPSLATE_TILES.defaultBlockState()
                        : (hash < 8 ? Blocks.CRACKED_DEEPSLATE_TILES.defaultBlockState() : Blocks.GRAY_CONCRETE.defaultBlockState());
                setBlock(x, 0, z, floor);
            }
        }

        // Reinforced back wall with iron bars & warning lantern
        for (int x = -3; x <= 3; x++) {
            setBlock(x, 1, -3, Blocks.POLISHED_DEEPSLATE.defaultBlockState());
            setBlock(x, 2, -3, (x == 0 || x == 1) ? Blocks.IRON_BARS.defaultBlockState() : Blocks.DEEPSLATE_BRICKS.defaultBlockState());
            setBlock(x, 3, -3, Blocks.DEEPSLATE_BRICKS.defaultBlockState());
        }

        // Barricade & tactical crates
        setBlock(-1, 1, 0, Blocks.BARREL.defaultBlockState());
        setBlock(-2, 1, 0, Blocks.DEEPSLATE_BRICK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
        setBlock(-1, 2, 0, Blocks.SOUL_LANTERN.defaultBlockState());
        setBlock(2, 1, -1, Blocks.ANVIL.defaultBlockState());
        setBlock(3, 1, -2, Blocks.BARREL.defaultBlockState());
        setBlock(3, 2, -2, Blocks.REDSTONE_TORCH.defaultBlockState());

        // Creeping fungal corruption on the left flank
        setBlock(-3, 0, -1, Blocks.CRIMSON_NYLIUM.defaultBlockState());
        setBlock(-3, 1, -1, Blocks.CRIMSON_FUNGUS.defaultBlockState());
        setBlock(-2, 1, -2, Blocks.CRIMSON_ROOTS.defaultBlockState());
        setBlock(-3, 1, 1, Blocks.NETHER_WART_BLOCK.defaultBlockState());
    }

    /**
     * Computes dynamic packed light based on 3D distance from the scene's primary fire/lamp source.
     */
    public int computePackedLight(double x, double y, double z, double lightX, double lightY, double lightZ, float flicker) {
        double dx = x - lightX;
        double dy = y - lightY;
        double dz = z - lightZ;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        float blockLightF = (float) Math.max(1.5, 15.0 - dist * 2.35) + flicker * 1.4f;
        int blockLight = Mth.clamp(Math.round(blockLightF), 1, 15);
        int skyLight = 2; // moody night ambiance
        return LightTexture.pack(blockLight, skyLight);
    }

    @Override
    public float getShade(Direction direction, boolean shade) {
        if (!shade) return 1.0f;
        return switch (direction) {
            case DOWN -> 0.5f;
            case UP -> 1.0f;
            case NORTH, SOUTH -> 0.8f;
            case WEST, EAST -> 0.65f;
        };
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return null;
    }

    @Override
    public int getBrightness(LightLayer lightType, BlockPos pos) {
        return lightType == LightLayer.BLOCK ? 12 : 2;
    }

    @Override
    public int getRawBrightness(BlockPos pos, int amount) {
        return 12;
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        return 0xFF4D6B4A; // muted forest green for foliage/ferns
    }

    @Nullable
    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState());
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return Fluids.EMPTY.defaultFluidState();
    }

    @Override
    public int getHeight() {
        return 32;
    }

    @Override
    public int getMinBuildHeight() {
        return -4;
    }
}
