package me.matl114.hacks;

import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Stream;
import me.matl114.events.Listener;
import me.matl114.events.impl.RecipeClickable;
import me.matl114.hacks.utils.recipes.NetworkRecipe;
import me.matl114.hacks.utils.recipes.RecipeIngredient;
import me.matl114.hacks.utils.recipes.WrapRecipe;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.s2c.play.SynchronizeRecipesS2CPacket;
import net.minecraft.recipe.*;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

public class RecipeTasks {
    private static MinecraftClient mc = MinecraftClient.getInstance();
    private static Map<Identifier, WrapRecipe> CACHE;
    public static final Map EMPTY = Map.of();
    public static final Map<String, RecipeType> TYPE_MAP = new LinkedHashMap<>();

    public static boolean isVanillaRecipeType(String rid) {
        return Registries.RECIPE_TYPE.getOrEmpty(Identifier.tryParse(rid)).isPresent();
    }

    private static final Map<String, ItemStack> SUPPORT_VANILLA_RTYPE = Map.of(
            "minecraft:crafting", new ItemStack(Items.CRAFTING_TABLE),
            "minecraft:smelting", new ItemStack(Items.FURNACE),
            "minecraft:blasting", new ItemStack(Items.BLAST_FURNACE),
            "minecraft:smoking", new ItemStack(Items.SMOKER),
            "minecraft:campfire_cooking", new ItemStack(Items.CAMPFIRE),
            "minecraft:stonecutting", new ItemStack(Items.STONECUTTER),
            "minecraft:smithing", new ItemStack(Items.SMITHING_TABLE));

    public static ItemStack getVanillaRecipeTypeIcon(String rid) {
        return SUPPORT_VANILLA_RTYPE.getOrDefault(rid, null);
    }

    public static Map<Identifier, WrapRecipe> getAllRecipe() {
        init();
        return CACHE != null ? CACHE : Collections.emptyMap();
    }

    private static void init() {
        if (CACHE == null && mc.world != null && mc.getNetworkHandler() != null) {
            CACHE = new LinkedHashMap<>();
            RecipeManager manager = mc.getNetworkHandler().getRecipeManager();
            for (RecipeType<?> type : Registries.RECIPE_TYPE) {
                var recipes = (List<RecipeEntry>) (Object) manager.listAllOfType((RecipeType) type);
                for (RecipeEntry<?> recipe : recipes) {
                    CACHE.put(recipe.id(), NetworkRecipeWrap.of(recipe, type, mc.world.getRegistryManager()));
                }
            }
        }
    }

    private static void resetCache() {
        if (CACHE != null) {
            CACHE.clear();
        }
        CACHE = null;
    }

    public static RecipeIngredient[] transfer3x3RecipeDisplay(Recipe<?> instance, RecipeIngredient[] ingred) {

        RecipeIngredient[] ingredients = new RecipeIngredient[9];

        if (instance instanceof ShapedRecipe shaped) {
            List<Ingredient> raw = RecipeTasks.getIngredients(shaped);
            int width = shaped.getWidth();
            int height = shaped.getHeight();
            for (int i = 0; i < 3; ++i) {
                for (int j = 0; j < 3; ++j) {
                    if (i < height && j < width) {
                        ingredients[3 * i + j] =
                                new RecipeIngredient(RecipeTasks.streamIngredientOptions(raw.get(width * i + j))
                                        .toArray(ItemStack[]::new));
                    } else {
                        ingredients[3 * i + j] = RecipeIngredient.EMPTY;
                    }
                }
            }
        } else {
            System.arraycopy(ingred, 0, ingredients, 0, ingred.length);
            for (int i = ingred.length; i < 9; ++i) {
                ingredients[i] = RecipeIngredient.EMPTY;
            }
        }
        return ingredients;
    }

    public static List<Ingredient> getIngredients(Recipe<?> recipe) {
        return recipe.getIngredients();
    }

    public static Stream<ItemStack> streamIngredientOptions(Ingredient ingredient) {
        return Arrays.stream(ingredient.getMatchingStacks());
    }

    public static List<Ingredient> getIngredients(RecipeEntry<?> recipeEntry) {
        return recipeEntry.value().getIngredients();
    }

    public static ItemStack getRecipeResult(RecipeEntry<?> recipeEntry) {
        return recipeEntry.value().getResult(MinecraftClient.getInstance().world.getRegistryManager());
    }

    public static Optional<WrapRecipe> lookupRecipe(RecipeClickable clickable) {
        if (clickable instanceof WrapRecipe entry) {
            return Optional.of(entry);
        } else {
            NetworkRecipeId recipeId = clickable.getInternalId().orElse(null);
            if (recipeId != null) {
                return CACHE.values().stream()
                        .filter(s -> Objects.equals(recipeId, s.getInternalId().orElse(null)))
                        .findFirst();
            } else {
                return Optional.empty();
            }
        }
    }

    static {
        //        Listener.getServerDisconnectPoint().registerHandler((v)->{
        //            resetCache();
        //        });
        Listener.getServerLeavePoint().registerHandler((v) -> {
            resetCache();
        });
        Listener.getPacketPostHandlePoint()
                .getChannel(RecipeBookAddS2CPacket.class)
                .registerHandler(RecipeTasks::addRecipe);
        Listener.getPacketPostHandlePoint()
                .getChannel(RecipeBookRemoveS2CPacket.class)
                .registerHandler(RecipeTasks::removeRecipe);
        Listener.getPacketPostHandlePoint()
                .getChannel(SynchronizeRecipesS2CPacket.class)
                .registerHandler((Consumer<Event<SynchronizeRecipesS2CPacket>>) (p) -> resetCache());
    }
}
