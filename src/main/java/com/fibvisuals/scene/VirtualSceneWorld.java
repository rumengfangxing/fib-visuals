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
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

import javax.annotation.Nullable;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Lightweight zero-server virtual block world for Stage 3 3D main menu scenes.
 * Supports built-in handcrafted presets enriched with modpack blocks (Create, Biomancy,
 * Fungal Infection: Spore, Farmer's Delight) with graceful vanilla fallbacks,
 * plus vanilla Structure Block (.nbt) files.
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
     * Resolves the first installed mod block from candidateIds, falling back cleanly to a vanilla block
     * if running outside the full modpack.
     */
    private static BlockState modBlock(Block fallback, String... candidateIds) {
        for (String id : candidateIds) {
            ResourceLocation loc = ResourceLocation.tryParse(id);
            if (loc == null) continue;
            Optional<Block> opt = BuiltInRegistries.BLOCK.getOptional(loc);
            if (opt.isPresent() && opt.get() != Blocks.AIR) {
                return opt.get().defaultBlockState();
            }
        }
        return fallback.defaultBlockState();
    }

    private static BlockState withLit(BlockState state, boolean lit) {
        if (state.hasProperty(BlockStateProperties.LIT)) {
            return state.setValue(BlockStateProperties.LIT, lit);
        }
        if (state.hasProperty(BlockStateProperties.POWERED)) {
            return state.setValue(BlockStateProperties.POWERED, lit);
        }
        return state;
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
     * Preset #1: Crimson Quarantine Perimeter (菌染封锁线)
     * Uses Create industrial iron / weathered iron / metal girders / rose quartz alert lamp
     * contrasted against encroaching Biomancy malignant/primal flesh & Spore mycelium.
     */
    public void buildCrimsonPerimeterPreset() {
        blocks.clear();

        BlockState indIron = modBlock(Blocks.POLISHED_DEEPSLATE, "create:industrial_iron_block");
        BlockState weatheredIron = modBlock(Blocks.DEEPSLATE_TILES, "create:weathered_iron_block");
        BlockState girder = modBlock(Blocks.DEEPSLATE_BRICK_WALL, "create:metal_girder");
        BlockState alertLamp = withLit(modBlock(Blocks.SHROOMLIGHT, "create:rose_quartz_lamp"), true);
        BlockState supplyCrate = modBlock(Blocks.BARREL, "create:andesite_casing", "farmersdelight:spruce_cabinet");
        BlockState copperBox = modBlock(Blocks.POLISHED_DEEPSLATE, "create:copper_casing");

        BlockState malignantFlesh = modBlock(Blocks.NETHER_WART_BLOCK, "biomancy:malignant_flesh", "spore:mycelium");
        BlockState primalFlesh = modBlock(Blocks.CRIMSON_NYLIUM, "biomancy:primal_flesh", "biomancy:fibrous_flesh");
        BlockState bioBloom = modBlock(Blocks.CRIMSON_FUNGUS, "biomancy:primal_bloom");
        BlockState bioSpike = modBlock(Blocks.CRIMSON_ROOTS, "biomancy:flesh_spike");
        BlockState bioLight = modBlock(Blocks.SHROOMLIGHT, "biomancy:bloomlight");

        // 1. Industrial steel & cracked deepslate checkpoint floor with creeping malignant biomass
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 4; z++) {
                if (Math.hypot(x, z) > 5.8) continue;
                int hash = Math.floorMod(x * 73856093 ^ z * 19349663, 100);
                BlockState floor;
                if ((x <= -2 && z <= 0) || (x >= 2 && z <= -2)) {
                    floor = hash < 58 ? malignantFlesh : primalFlesh;
                } else if (hash < 32) {
                    floor = weatheredIron;
                } else if (hash < 62) {
                    floor = Blocks.CRACKED_DEEPSLATE_TILES.defaultBlockState();
                } else if (hash < 84) {
                    floor = Blocks.DEEPSLATE_TILES.defaultBlockState();
                } else {
                    floor = indIron;
                }
                setBlock(x, 0, z, floor);
            }
        }

        // 2. Left flank quarantine beacon tower (Create industrial iron + metal girder + rose quartz alert lamp)
        setBlock(-2, 1, 0, indIron);
        setBlock(-2, 2, 0, girder);
        setBlock(-2, 3, 0, alertLamp);
        setBlock(-1, 1, 1, Blocks.DEEPSLATE_BRICK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));

        // 3. Right-side tactical supply stack framing the player's flank
        setBlock(2, 1, -1, supplyCrate);
        setBlock(3, 1, -1, copperBox);
        setBlock(2, 2, -1, Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));

        // 4. Breached industrial quarantine wall & girders (z = -2..-3)
        for (int x = -4; x <= 4; x++) {
            if (x == 0 || x == 1) {
                setBlock(x, 1, -2, Blocks.DEEPSLATE_BRICK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
                setBlock(x, 1, -3, weatheredIron);
                setBlock(x, 2, -3, Blocks.IRON_BARS.defaultBlockState());
                setBlock(x, 3, -3, Blocks.IRON_BARS.defaultBlockState());
            } else if (Math.abs(x) == 2) {
                setBlock(x, 1, -3, indIron);
                setBlock(x, 2, -3, girder);
                setBlock(x, 3, -3, indIron);
                if (x == -2) {
                    setBlock(x, 4, -3, alertLamp);
                }
            } else {
                setBlock(x, 1, -3, weatheredIron);
                setBlock(x, 2, -3, Blocks.IRON_BARS.defaultBlockState());
                setBlock(x, 3, -3, indIron);
            }
        }

        // 5. Encroaching Biomancy / Spore fungal-flesh infestation
        setBlock(-3, 1, -1, malignantFlesh);
        setBlock(-3, 2, -1, bioBloom);
        setBlock(-2, 1, -1, bioSpike);
        setBlock(-1, 1, -2, bioBloom);
        setBlock(3, 1, -2, malignantFlesh);
        setBlock(3, 2, -2, bioLight);
        setBlock(2, 1, -2, bioSpike);
        setBlock(-3, 1, 1, bioSpike);
    }

    /**
     * Preset #2: Campfire Outpost (篝火营地)
     * Uses Farmer's Delight camp crates/rice bags/cabinets/straw bales + Create field equipment,
     * with subtle Biomancy fungal overgrowth lurking in the dark outer treeline.
     */
    public void buildCampfireOutpostPreset() {
        blocks.clear();

        BlockState riceBag = modBlock(Blocks.HAY_BLOCK, "farmersdelight:rice_bag", "farmersdelight:straw_bale");
        BlockState rationCrate = modBlock(Blocks.BARREL, "farmersdelight:carrot_crate", "farmersdelight:potato_crate");
        BlockState campCabinet = modBlock(Blocks.BARREL, "farmersdelight:spruce_cabinet");
        BlockState fieldBox = modBlock(Blocks.POLISHED_DEEPSLATE, "create:copper_casing", "create:andesite_casing");
        BlockState malignantFlesh = modBlock(Blocks.CRIMSON_FUNGUS, "biomancy:malignant_flesh");
        BlockState bioBloom = modBlock(Blocks.CRIMSON_FUNGUS, "biomancy:primal_bloom");

        // 1. Irregular organic ground clearing (y = 0)
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 4; z++) {
                double dist = Math.hypot(x, z);
                if (dist > 5.6) continue;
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

        // 2. Central lit campfire at (0, 1, 1) [center (0.5, 1.35, 1.5)] + fire-ring slab
        setBlock(0, 1, 1, Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
        setBlock(-1, 1, 1, Blocks.MOSSY_COBBLESTONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));

        // 3. Player's sitting log bench (spruce log along X at z = 0, top surface y = 2.0)
        BlockState logX = Blocks.STRIPPED_SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        BlockState spruceLogX = Blocks.SPRUCE_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
        setBlock(1, 1, 0, logX);
        setBlock(2, 1, 0, spruceLogX);

        // 4. Modded camp supply corner (Farmer's Delight crates/rice bag/cabinet + lantern)
        setBlock(3, 1, -1, campCabinet);
        setBlock(3, 2, -1, Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));
        setBlock(2, 1, -1, riceBag);
        setBlock(-2, 1, 0, rationCrate);
        setBlock(-2, 1, -1, fieldBox);

        // 5. Ruined perimeter wall & dark spruce trees in backdrop (z = -3)
        setBlock(-2, 1, -3, Blocks.MOSSY_STONE_BRICKS.defaultBlockState());
        setBlock(-2, 2, -3, Blocks.CRACKED_STONE_BRICKS.defaultBlockState());
        setBlock(-1, 1, -3, Blocks.STONE_BRICKS.defaultBlockState());
        setBlock(-1, 2, -3, Blocks.STONE_BRICK_WALL.defaultBlockState());
        setBlock(0, 1, -3, Blocks.MOSSY_COBBLESTONE.defaultBlockState());
        setBlock(-3, 1, -2, Blocks.CRACKED_STONE_BRICKS.defaultBlockState());
        setBlock(-3, 2, -2, Blocks.STONE_BRICK_WALL.defaultBlockState());
        setBlock(-3, 3, -2, Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));

        for (int y = 1; y <= 4; y++) {
            setBlock(4, y, -3, Blocks.SPRUCE_LOG.defaultBlockState());
            setBlock(-4, y, -3, Blocks.DARK_OAK_LOG.defaultBlockState());
        }
        setBlock(4, 4, -2, Blocks.SPRUCE_LEAVES.defaultBlockState());
        setBlock(3, 4, -3, Blocks.SPRUCE_LEAVES.defaultBlockState());
        setBlock(-4, 4, -2, Blocks.DARK_OAK_LEAVES.defaultBlockState());

        // 6. Subtle FIB fungal overgrowth accents lurking in outer shadows
        setBlock(-2, 1, -2, bioBloom);
        setBlock(2, 1, -3, malignantFlesh);
        setBlock(-3, 1, 0, Blocks.FERN.defaultBlockState());
        setBlock(-1, 1, -2, Blocks.FERN.defaultBlockState());
    }

    /**
     * Preset #3: Quarantine Bunker (隔离哨站)
     * Uses Create heavy railway/industrial/brass casings & metal girders for a high-tech
     * containment checkpoint, with Biomancy bio-specimen containment behind iron bars.
     */
    public void buildQuarantineBunkerPreset() {
        blocks.clear();

        BlockState indIron = modBlock(Blocks.POLISHED_DEEPSLATE, "create:industrial_iron_block");
        BlockState weatheredIron = modBlock(Blocks.DEEPSLATE_TILES, "create:weathered_iron_block");
        BlockState railCasing = modBlock(Blocks.POLISHED_BLACKSTONE_BRICKS, "create:railway_casing");
        BlockState brassCasing = modBlock(Blocks.BARREL, "create:brass_casing");
        BlockState girder = modBlock(Blocks.DEEPSLATE_BRICK_WALL, "create:metal_girder");
        BlockState alertLamp = withLit(modBlock(Blocks.REDSTONE_TORCH, "create:rose_quartz_lamp"), true);
        BlockState bioMembrane = modBlock(Blocks.NETHER_WART_BLOCK, "biomancy:impermeable_membrane", "biomancy:malignant_flesh");
        BlockState bioLight = modBlock(Blocks.SHROOMLIGHT, "biomancy:bloomlight");

        // 1. Heavy steel bunker deck floor (y = 0)
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 4; z++) {
                if (Math.hypot(x, z) > 5.8) continue;
                int hash = Math.floorMod(x * 31337 ^ z * 1337, 100);
                BlockState floor;
                if (Math.abs(x) == 2 || z == -1) {
                    floor = indIron;
                } else if (hash < 45) {
                    floor = weatheredIron;
                } else if (hash < 78) {
                    floor = Blocks.DEEPSLATE_TILES.defaultBlockState();
                } else {
                    floor = Blocks.CRACKED_DEEPSLATE_TILES.defaultBlockState();
                }
                setBlock(x, 0, z, floor);
            }
        }

        // 2. Left flank checkpoint console & soul lantern (frames left without blocking sentry)
        setBlock(-2, 1, 0, railCasing);
        setBlock(-2, 2, 0, Blocks.SOUL_LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));
        setBlock(-1, 1, 1, Blocks.DEEPSLATE_BRICK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));

        // 3. Right flank brass control terminal & girder post
        setBlock(2, 1, 0, brassCasing);
        setBlock(2, 2, -1, girder);
        setBlock(2, 1, -1, railCasing);

        // 4. Reinforced bunker blast wall & observation window (z = -3)
        for (int x = -4; x <= 4; x++) {
            setBlock(x, 1, -3, indIron);
            if (x >= -1 && x <= 1) {
                setBlock(x, 2, -3, Blocks.IRON_BARS.defaultBlockState());
                setBlock(x, 3, -3, Blocks.IRON_BARS.defaultBlockState());
            } else if (Math.abs(x) == 2) {
                setBlock(x, 2, -3, girder);
                setBlock(x, 3, -3, indIron);
            } else {
                setBlock(x, 2, -3, weatheredIron);
                setBlock(x, 3, -3, indIron);
            }
            setBlock(x, 4, -3, indIron);
        }

        // 5. Bio-containment specimen glow visible behind the observation bars (z = -4) + alert beacon
        setBlock(0, 1, -4, bioMembrane);
        setBlock(0, 2, -4, bioLight);
        setBlock(-3, 2, -2, alertLamp);
        setBlock(3, 1, -2, railCasing);
        setBlock(3, 2, -2, Blocks.SOUL_LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, false));
    }

    /**
     * Computes dynamic packed block+sky light for any 3D point based on distance from the active light source.
     */
    public int computePackedLight(double x, double y, double z, float lx, float ly, float lz, float flicker) {
        double dx = x - lx;
        double dy = (y - ly) * 0.80;
        double dz = z - lz;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        float blockLightF = 15.0f - (float) (dist * 2.15) + flicker * 0.85f;
        int blockLight = Mth.clamp(Math.round(blockLightF), 4, 15);
        int skyLight = 4;
        return LightTexture.pack(blockLight, skyLight);
    }

    @Override
    public float getShade(Direction direction, boolean shade) {
        if (!shade) return 1.0f;
        return switch (direction) {
            case DOWN -> 0.55f;
            case UP -> 1.0f;
            case NORTH, SOUTH -> 0.80f;
            case WEST, EAST -> 0.68f;
        };
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return null;
    }

    @Override
    public int getBrightness(LightLayer layer, BlockPos pos) {
        return layer == LightLayer.BLOCK ? 12 : 4;
    }

    @Override
    public int getRawBrightness(BlockPos pos, int amount) {
        return Math.max(0, 12 - amount);
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        return 0x5A7A4A;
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
        return -8;
    }
}
