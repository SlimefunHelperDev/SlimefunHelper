package me.matl114.hacks.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.registry.Registries;
import net.minecraft.state.property.Property;

public final class WoodVariantUtils {
    private static final List<String> WOOD_TYPES = List.of(
            "oak",
            "spruce",
            "birch",
            "jungle",
            "acacia",
            "cherry",
            "dark_oak",
            "pale_oak",
            "mangrove",
            "bamboo",
            "crimson",
            "warped");

    private WoodVariantUtils() {}

    public static boolean isWoodBlock(Block block) {
        return Holder.DATA.blockToShape.containsKey(block);
    }

    public static boolean isSimilarWoodBlock(Block a, Block b) {
        if (a == b) {
            return false;
        }
        String aShape = Holder.DATA.blockToShape.get(a);
        return aShape != null && Objects.equals(aShape, Holder.DATA.blockToShape.get(b));
    }

    public static List<Block> getSimilarWoodBlocks(Block block) {
        String shape = Holder.DATA.blockToShape.get(block);
        List<Block> blocks = shape == null ? null : Holder.DATA.shapeToBlocks.get(shape);
        if (blocks == null || blocks.size() <= 1) {
            return List.of();
        }
        List<Block> similarBlocks = new ArrayList<>(blocks.size() - 1);
        for (Block similarBlock : blocks) {
            if (similarBlock != block) {
                similarBlocks.add(similarBlock);
            }
        }
        return List.copyOf(similarBlocks);
    }

    public static BlockState copyProperties(BlockState from, Block to) {
        if (from.getBlock() == to) {
            return from;
        }
        BlockState result = to.getDefaultState();
        for (Property<?> property : from.getProperties()) {
            if (to.getStateManager().getProperties().contains(property)) {
                result = copyProperty(from, result, property);
            }
        }
        return result;
    }

    private static <T extends Comparable<T>> BlockState copyProperty(
            BlockState from, BlockState to, Property<T> property) {
        return to.with(property, from.get(property));
    }

    private static WoodVariantData buildData() {
        Map<String, String> pathToShape = new LinkedHashMap<>();
        String[] suffixes = {
            "planks",
            "stairs",
            "slab",
            "fence",
            "fence_gate",
            "door",
            "trapdoor",
            "pressure_plate",
            "button",
            "sign",
            "wall_sign",
            "hanging_sign",
            "wall_hanging_sign",
            "shelf"
        };
        String[] shapes = {
            "planks",
            "stairs",
            "slab",
            "fence",
            "fence_gate",
            "door",
            "trapdoor",
            "pressure_plate",
            "button",
            "sign",
            "wall_sign",
            "hanging_sign",
            "wall_hanging_sign",
            "shelf"
        };
        for (String woodType : WOOD_TYPES) {
            for (int i = 0; i < suffixes.length; ++i) {
                addPath(pathToShape, woodType + "_" + suffixes[i], shapes[i]);
            }
            if (woodType.equals("bamboo")) {
                addPath(pathToShape, "bamboo_block", "log");
                addPath(pathToShape, "stripped_bamboo_block", "stripped_log");
            } else if (woodType.equals("crimson") || woodType.equals("warped")) {
                addPath(pathToShape, woodType + "_stem", "log");
                addPath(pathToShape, woodType + "_hyphae", "wood");
                addPath(pathToShape, "stripped_" + woodType + "_stem", "stripped_log");
                addPath(pathToShape, "stripped_" + woodType + "_hyphae", "stripped_wood");
            } else {
                addPath(pathToShape, woodType + "_log", "log");
                addPath(pathToShape, woodType + "_wood", "wood");
                addPath(pathToShape, "stripped_" + woodType + "_log", "stripped_log");
                addPath(pathToShape, "stripped_" + woodType + "_wood", "stripped_wood");
            }
        }

        Map<Block, String> blockToShape = new LinkedHashMap<>();
        Map<String, Block> pathToBlock = new HashMap<>();
        for (Block block : Registries.BLOCK) {
            var id = Registries.BLOCK.getId(block);
            if (!id.getNamespace().equals("minecraft")) {
                continue;
            }
            String shape = pathToShape.get(id.getPath());
            if (shape != null) {
                blockToShape.put(block, shape);
                pathToBlock.put(id.getPath(), block);
            }
        }

        Map<String, List<Block>> mutableShapeToBlocks = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : pathToShape.entrySet()) {
            Block block = pathToBlock.get(entry.getKey());
            if (block != null) {
                mutableShapeToBlocks
                        .computeIfAbsent(entry.getValue(), key -> new ArrayList<>())
                        .add(block);
            }
        }
        Map<String, List<Block>> shapeToBlocks = new LinkedHashMap<>();
        mutableShapeToBlocks.forEach((shape, blocks) -> shapeToBlocks.put(shape, List.copyOf(blocks)));

        return new WoodVariantData(
                Collections.unmodifiableMap(blockToShape), Collections.unmodifiableMap(shapeToBlocks));
    }

    private static void addPath(Map<String, String> pathToShape, String path, String shape) {
        pathToShape.put(path, shape);
    }

    private static final class Holder {
        private static final WoodVariantData DATA = buildData();
    }

    private static final class WoodVariantData {
        private final Map<Block, String> blockToShape;
        private final Map<String, List<Block>> shapeToBlocks;

        private WoodVariantData(Map<Block, String> blockToShape, Map<String, List<Block>> shapeToBlocks) {
            this.blockToShape = blockToShape;
            this.shapeToBlocks = shapeToBlocks;
        }
    }
}
