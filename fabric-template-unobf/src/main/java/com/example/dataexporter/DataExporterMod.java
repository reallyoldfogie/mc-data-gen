package com.example.dataexporter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.google.gson.JsonObject;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.core.component.DataComponents;
import com.mojang.authlib.GameProfile;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class DataExporterMod implements ModInitializer {

    private static final Logger LOGGER = LoggerFactory.getLogger("data_exporter");

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    @Override
    public void onInitialize() {
        LOGGER.info("[DataExporter] onInitialize");

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            LOGGER.info("[DataExporter] SERVER_STARTED callback");
            try {
                dumpAllBlockStates(server);
                dumpItems(server);
                dumpEnchantments(server);
                dumpEntities(server);
                dumpPoses(server);
            } catch (IOException e) {
                LOGGER.error("[DataExporter] Failed to dump data", e);
            } catch (IllegalAccessException e) {
                LOGGER.error("[DataExporter] Failed to dump data", e);
            } finally {
                LOGGER.info("[DataExporter] Stopping server after export");
                server.halt(false);
            }
        });
    }

    private void dumpAllBlockStates(MinecraftServer server) throws IOException {
        Path runDir = server.getServerDirectory();
        Path outDir = runDir.resolve("data");
        Files.createDirectories(outDir);
        Path outFile = outDir.resolve("blocks.json");

        LOGGER.info("[DataExporter] Writing block data to {}", outFile.toAbsolutePath());

        List<JsonObject> allEntries = new ArrayList<>();

        ServerLevel level = server.overworld();
        BlockPos pos = BlockPos.ZERO;
        CollisionContext ctx = CollisionContext.empty();

        for (Block block : BuiltInRegistries.BLOCK) {
            Identifier id = BuiltInRegistries.BLOCK.getKey(block);

            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                JsonObject entry = new JsonObject();
                entry.addProperty("block_id", id.toString());
                entry.add("properties", serializeProperties(state));

                VoxelShape collision = state.getCollisionShape(level, pos, ctx);
                entry.add("collision_boxes", serializeShape(collision));

                VoxelShape outline = state.getShape(level, pos, ctx);
                entry.add("outline_boxes", serializeShape(outline));

                entry.addProperty("air", state.isAir());
                entry.addProperty("opaque", state.canOcclude());
                entry.addProperty("solid_block", state.isRedstoneConductor(level, pos));
                entry.addProperty("replaceable", state.canBeReplaced());
                entry.addProperty("blocks_movement", !collision.isEmpty());

                boolean climbable = state.is(BlockTags.CLIMBABLE);
                entry.addProperty("climbable", climbable);

                boolean doorLike = state.is(BlockTags.DOORS)
                        || state.is(BlockTags.TRAPDOORS)
                        || state.is(BlockTags.FENCE_GATES);
                entry.addProperty("door_like", doorLike);

                boolean fenceLike = state.is(BlockTags.FENCES)
                        || state.is(BlockTags.WALLS);
                entry.addProperty("fence_like", fenceLike);

                boolean slab = state.is(BlockTags.SLABS);
                boolean stair = state.is(BlockTags.STAIRS);
                entry.addProperty("slab", slab);
                entry.addProperty("stair", stair);

                boolean logOrLeaf = state.is(BlockTags.LOGS)
                        || state.is(BlockTags.LEAVES);
                entry.addProperty("log_or_leaf", logOrLeaf);

                var fluidState = state.getFluidState();
                boolean isWater = fluidState.is(FluidTags.WATER);
                boolean isLava = fluidState.is(FluidTags.LAVA);
                boolean isFluid = !fluidState.isEmpty();

                entry.addProperty("water", isWater);
                entry.addProperty("lava", isLava);
                entry.addProperty("fluid", isFluid);

                float hardness = state.getDestroySpeed(level, pos);
                entry.addProperty("hardness", hardness);
                entry.addProperty("resistance", block.getExplosionResistance());

                Item blockItem = block.asItem();
                int stackSize = (blockItem != null && blockItem != Items.AIR)
                        ? blockItem.getDefaultMaxStackSize() : 0;
                entry.addProperty("stack_size", stackSize);

                entry.addProperty("diggable", hardness >= 0);

                JsonArray materialArray = new JsonArray();
                if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)) materialArray.add("mineable/pickaxe");
                if (state.is(BlockTags.MINEABLE_WITH_AXE)) materialArray.add("mineable/axe");
                if (state.is(BlockTags.MINEABLE_WITH_SHOVEL)) materialArray.add("mineable/shovel");
                if (state.is(BlockTags.MINEABLE_WITH_HOE)) materialArray.add("mineable/hoe");
                entry.add("material", materialArray);

                allEntries.add(entry);
            }
        }

        allEntries.sort(Comparator.comparing(entry -> entry.get("block_id").getAsString()));

        JsonArray allStates = new JsonArray();
        for (JsonObject entry : allEntries) {
            allStates.add(entry);
        }

        try (var writer = new OutputStreamWriter(
                Files.newOutputStream(outFile),
                StandardCharsets.UTF_8)) {
            GSON.toJson(allStates, writer);
        }

        LOGGER.info("[DataExporter] Finished writing {} blockstates", allStates.size());
    }

    private void dumpItems(MinecraftServer server) throws IOException, IllegalAccessException {
        Path runDir = server.getServerDirectory();
        Path outDir = runDir.resolve("data");
        Files.createDirectories(outDir);
        Path outFile = outDir.resolve("items.json");
        List<Map<String, Object>> allItems = new ArrayList<>();

        LOGGER.info("[DataExporter] Starting item export");
        for (Identifier id : BuiltInRegistries.ITEM.keySet()) {
            Item item = BuiltInRegistries.ITEM.getValue(id);
            Map<String, Object> info = collectItemInfo(id, item, server);
            allItems.add(info);
        }

        allItems.sort(Comparator.comparing(item -> item.get("id").toString()));
        try (var writer = new OutputStreamWriter(
                Files.newOutputStream(outFile),
                StandardCharsets.UTF_8)) {
            GSON.toJson(allItems, writer);
        }
        LOGGER.info("[DataExporter] Finished writing {} items", allItems.size());
    }

    private void dumpPoses(MinecraftServer server) throws IOException {
        Path runDir = server.getServerDirectory();
        Path outDir = runDir.resolve("data");
        Files.createDirectories(outDir);
        Path outFile = outDir.resolve("poses.json");

        LinkedHashMap<String, String> poseMap = new LinkedHashMap<>();
        for (Pose pose : Pose.values()) {
            poseMap.put(Integer.toString(pose.ordinal()), pose.name().toLowerCase());
        }

        LOGGER.info("[DataExporter] Writing {} entity poses to {}", poseMap.size(), outFile.toAbsolutePath());
        try (var writer = new OutputStreamWriter(
                Files.newOutputStream(outFile),
                StandardCharsets.UTF_8)) {
            GSON.toJson(poseMap, writer);
        }
    }

    private void dumpEntities(MinecraftServer server) throws IOException {
        Path runDir = server.getServerDirectory();
        Path outDir = runDir.resolve("data");
        Files.createDirectories(outDir);
        Path outFile = outDir.resolve("entities.json");

        ServerLevel level = server.overworld();
        List<Map<String, Object>> allEntities = new ArrayList<>();

        LOGGER.info("[DataExporter] Starting entity export");
        for (EntityType<?> entityType : BuiltInRegistries.ENTITY_TYPE) {
            Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(entityType);
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("entity_id", id.toString());
            info.put("spawn_group", entityType.getCategory().name());
            info.put("fire_immune", entityType.fireImmune());

            var defaultDims = entityType.getDimensions();
            info.put("default_dimensions", serializeEntityDimensions(defaultDims));

            String entityId = id.toString();
            Entity entity = null;

            if (entityId.equals("minecraft:player")) {
                try {
                    GameProfile dummyProfile = new GameProfile(UUID.randomUUID(), "DataGenPlayer");
                    // ServerPlayer's constructor eagerly reads clientInformation.language()
                    // during construction, so passing null (as this used to) always throws a
                    // NullPointerException here — use the client-facing default instead.
                    entity = new ServerPlayer(level.getServer(), level, dummyProfile,
                            net.minecraft.server.level.ClientInformation.createDefault());
                    LOGGER.info("[DataExporter] Entity instantiation OK: {}", id);
                } catch (Exception e) {
                    LOGGER.info("[DataExporter] Entity instantiation FAILED: {} - {}", id, e.getMessage());
                    entity = null;
                }
            } else {
                entity = EntityLookupFactory.createEntity(entityType, level);
                if (entity == null) {
                    LOGGER.info("[DataExporter] Entity instantiation FAILED: {}", id);
                } else {
                    LOGGER.info("[DataExporter] Entity instantiation OK: {}", id);
                }
            }

            Map<String, Object> poseDims = new TreeMap<>();
            if (entity != null) {
                for (Pose pose : Pose.values()) {
                    try {
                        var dims = entity.getDimensions(pose);
                        String poseName = pose.name().toLowerCase();

                        if (dims.width() == 0.2f && dims.height() == 0.2f && dims.eyeHeight() == 0.2f && dims.fixed()) {
                            continue;
                        }

                        if (dims.width() != defaultDims.width() || dims.height() != defaultDims.height()
                                || dims.eyeHeight() != defaultDims.eyeHeight()) {
                            poseDims.put(poseName, serializeEntityDimensions(dims));
                        }
                    } catch (Exception e) {
                        // Skip poses that don't exist for this entity
                    }
                }
            } else if (entityId.equals("minecraft:player")) {
                poseDims.put("standing", serializeEntityDimensions(defaultDims));
                Map<String, Object> crouchDims = new LinkedHashMap<>();
                crouchDims.put("width", 0.6);
                crouchDims.put("height", 1.5);
                crouchDims.put("eye_height", 1.27);
                crouchDims.put("fixed", false);
                poseDims.put("crouching", crouchDims);
                Map<String, Object> swimDims = new LinkedHashMap<>();
                swimDims.put("width", 0.6);
                swimDims.put("height", 0.6);
                swimDims.put("eye_height", 0.6);
                swimDims.put("fixed", false);
                poseDims.put("swimming", swimDims);
            }
            info.put("pose_dimensions", poseDims);

            // Attributes come from the entity type's registered default
            // attribute supplier (see extractAttributes(EntityType)) and don't
            // depend on successful instantiation, so they're computed
            // unconditionally rather than inside the entity-dependent block below.
            info.put("attributes", extractAttributes(entityType));

            try {
                if (entity != null) {
                    List<Map<String, Object>> sizeVariants = extractSizeVariants(entity);
                    info.put("size_variants", sizeVariants);

                    if (entity instanceof AgeableMob animal) {
                        animal.setBaby(true);
                        var babyDimensions = animal.getDimensions(Pose.STANDING);
                        if (babyDimensions != defaultDims) {
                            info.put("baby_dimensions",
                                    serializeEntityDimensions(babyDimensions));
                        }
                    }
                } else {
                    info.put("size_variants", Collections.emptyList());
                }
            } catch (Exception e) {
                LOGGER.info("[DataExporter] Could not instantiate {}: {}", id, e.getMessage());
                info.put("size_variants", Collections.emptyList());
            } finally {
                if (entity != null) {
                    entity.discard();
                }
            }

            List<String> tags = new ArrayList<>();
            Holder<EntityType<?>> entry = BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(entityType);
            entry.tags().forEach(tagKey -> tags.add(tagKey.location().toString()));
            Collections.sort(tags);
            info.put("tags", tags);

            allEntities.add(info);
        }

        allEntities.sort(Comparator.comparing(entry -> entry.get("entity_id").toString()));
        try (var writer = new OutputStreamWriter(Files.newOutputStream(outFile), StandardCharsets.UTF_8)) {
            GSON.toJson(allEntities, writer);
        }
        LOGGER.info("[DataExporter] Finished writing {} entities", allEntities.size());
    }

    // Every LivingEntity subtype's full default attribute set is registered
    // statically in DefaultAttributes, keyed purely by EntityType — this has
    // nothing to do with whether the entity itself could be instantiated.
    // AttributeSupplier doesn't expose a public way to enumerate all of its
    // entries (only single-attribute lookups), so its private "instances" map
    // is read via reflection. This replaces a fixed, hand-maintained list of
    // eight attribute names with a discovery mechanism that picks up every
    // attribute the entity type actually has by default (including ones like
    // flying_speed/jump_strength that the old fixed list never tried), and
    // needs no "generic." legacy-prefix fallback since it reads whatever id
    // this specific version's registry actually uses.
    private List<Map<String, Object>> extractAttributes(EntityType<?> entityType) {
        List<Map<String, Object>> attributes = new ArrayList<>();
        if (!DefaultAttributes.hasSupplier(entityType)) {
            return attributes;
        }
        try {
            // Safe: hasSupplier() only returns true for entries actually present
            // in DefaultAttributes' map, which is keyed by
            // EntityType<? extends LivingEntity>.
            @SuppressWarnings("unchecked")
            EntityType<? extends LivingEntity> livingType = (EntityType<? extends LivingEntity>) entityType;
            AttributeSupplier supplier = DefaultAttributes.getSupplier(livingType);

            Field instancesField = AttributeSupplier.class.getDeclaredField("instances");
            instancesField.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<Holder<Attribute>, AttributeInstance> instances =
                    (Map<Holder<Attribute>, AttributeInstance>) instancesField.get(supplier);

            for (Map.Entry<Holder<Attribute>, AttributeInstance> entry : instances.entrySet()) {
                Map<String, Object> attrInfo = new LinkedHashMap<>();
                attrInfo.put("name", entry.getKey().getRegisteredName());
                attrInfo.put("base_value", entry.getValue().getBaseValue());
                attributes.add(attrInfo);
            }
        } catch (Exception e) {
            LOGGER.info("[DataExporter] Could not extract attributes for {}: {}", entityType, e.toString());
        }
        // Sort by name so unchanged data regenerates byte-identical rather than
        // depending on the backing map's iteration order.
        attributes.sort(Comparator.comparing(attr -> (String) attr.get("name")));
        return attributes;
    }

    private List<Map<String, Object>> extractSizeVariants(Entity entity) {
        List<Map<String, Object>> variants = new ArrayList<>();
        try {
            if (entity instanceof Slime slimeEntity) {
                for (int size = 1; size <= 4; size++) {
                    try {
                        slimeEntity.setSize(size, false);
                        Map<String, Object> sizeInfo = new LinkedHashMap<>();
                        sizeInfo.put("size", size);
                        sizeInfo.put("dimensions",
                                serializeEntityDimensions(slimeEntity.getDimensions(Pose.STANDING)));
                        variants.add(sizeInfo);
                    } catch (Exception e) {
                        // Skip if size setting fails
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.debug("Could not extract size variants", e);
        }
        return variants;
    }

    private Map<String, Object> serializeEntityDimensions(EntityDimensions dimensions) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("width", dimensions.width());
        out.put("height", dimensions.height());
        out.put("eye_height", dimensions.eyeHeight());
        out.put("fixed", dimensions.fixed());
        return out;
    }

    private Map<String, Object> collectItemInfo(Identifier id, Item item, MinecraftServer server)
            throws IllegalAccessException {
        Map<String, Object> info = new LinkedHashMap<>();

        info.put("id", id.toString());
        info.put("max_stack_size", item.getDefaultMaxStackSize());
        info.put("translation_key", item.getDescriptionId());

        ItemStack stack = new ItemStack(item);

        Rarity rarity = stack.get(DataComponents.RARITY);
        if (rarity != null) {
            info.put("rarity", rarity.name());
        }

        // Every default component, serialized by its own codec (the same
        // JSON shape as /give and item modifiers), so per-version component
        // changes come through without per-field code here.
        JsonObject defaultComponents = serializeDefaultComponents(stack, server);
        info.put("fireproof", isFireproof(defaultComponents));

        info.put("use_animation", item.getUseAnimation(stack).name());

        List<String> tags = getItemTags(item);
        Map<String, Object> itemComponents = getItemComponents(item);

        info.put("tags", tags);
        info.put("components", itemComponents);
        info.put("default_components", defaultComponents);

        info.put("is_weapon", isWeapon(tags, itemComponents));
        info.put("is_food", isFood(itemComponents));

        return info;
    }

    private JsonObject serializeDefaultComponents(ItemStack stack, MinecraftServer server) {
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());
        TreeMap<String, JsonElement> sorted = new TreeMap<>();
        for (TypedDataComponent<?> component : stack.getComponents()) {
            JsonElement encoded = encodeComponent(component, ops);
            if (encoded == null) {
                continue; // transient component (no codec): never sent or saved
            }
            Identifier typeId = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(component.type());
            sorted.put(typeId == null ? component.type().toString() : typeId.toString(), encoded);
        }
        JsonObject out = new JsonObject();
        sorted.forEach(out::add);
        return out;
    }

    private static <T> JsonElement encodeComponent(TypedDataComponent<T> component, RegistryOps<JsonElement> ops) {
        Codec<T> codec = component.type().codec();
        if (codec == null) {
            return null;
        }
        return codec.encodeStart(ops, component.value())
                .resultOrPartial(err -> LOGGER.warn("[DataExporter] encoding component {}: {}", component.type(), err))
                .orElse(null);
    }

    // minecraft:damage_resistant {types: "#minecraft:is_fire"} (1.21.2+);
    // minecraft:fire_resistant kept for symmetry with the 1.21.1 template.
    static boolean isFireproof(JsonObject components) {
        if (components.has("minecraft:fire_resistant")) {
            return true;
        }
        JsonElement dr = components.get("minecraft:damage_resistant");
        if (dr == null || !dr.isJsonObject()) {
            return false;
        }
        JsonElement types = dr.getAsJsonObject().get("types");
        return types != null && types.isJsonPrimitive() && types.getAsString().equals("#minecraft:is_fire");
    }

    private void dumpEnchantments(MinecraftServer server) throws IOException {
        Path outFile = server.getServerDirectory().resolve("data").resolve("enchantments.json");
        Files.createDirectories(outFile.getParent());
        Registry<Enchantment> registry = server.registryAccess().lookup(Registries.ENCHANTMENT)
                .orElseThrow(() -> new IllegalStateException("no enchantment registry"));
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, server.registryAccess());

        List<Map<String, Object>> all = new ArrayList<>();
        registry.listElements().forEach(holder -> {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("id", holder.key().identifier().toString());
            info.put("max_level", holder.value().getMaxLevel());
            info.put("is_curse", holder.is(EnchantmentTags.CURSE));
            List<String> tags = new ArrayList<>();
            holder.tags().forEach(tag -> tags.add(tag.location().toString()));
            Collections.sort(tags);
            info.put("tags", tags);
            info.put("definition", Enchantment.DIRECT_CODEC.encodeStart(ops, holder.value())
                    .resultOrPartial(err -> LOGGER.warn("[DataExporter] encoding enchantment {}: {}", holder.key().identifier(), err))
                    .orElse(null));
            all.add(info);
        });
        all.sort(Comparator.comparing(e -> e.get("id").toString()));
        try (var writer = new OutputStreamWriter(Files.newOutputStream(outFile), StandardCharsets.UTF_8)) {
            GSON.toJson(all, writer);
        }
        LOGGER.info("[DataExporter] Finished writing {} enchantments", all.size());
    }

    private List<String> getItemTags(Item item) {
        List<String> tags = new ArrayList<>();
        Holder<Item> entry = BuiltInRegistries.ITEM.wrapAsHolder(item);

        entry.tags().forEach(tagKey -> {
            tags.add(tagKey.location().toString());
        });

        // tags() order isn't guaranteed stable; sort so unchanged data
        // regenerates byte-identical (matches the entity tags convention below).
        Collections.sort(tags);
        return tags;
    }

    private Map<String, Object> getItemComponents(Item item) {
        Map<String, Object> components = new LinkedHashMap<>();

        ItemStack stack = new ItemStack(item);
        var container = stack.getComponents();

        var food = stack.get(DataComponents.FOOD);
        if (food != null) {
            Map<String, Object> foodInfo = new LinkedHashMap<>();
            foodInfo.put("nutrition", food.nutrition());
            foodInfo.put("saturation", food.saturation());
            foodInfo.put("can_always_eat", food.canAlwaysEat());
            components.put("food", foodInfo);
        }

        Integer maxDamage = container.get(DataComponents.MAX_DAMAGE);
        Integer maxDamageStack = stack.get(DataComponents.MAX_DAMAGE);
        if (maxDamage != null) {
            components.put("max_damage", maxDamage);
        }

        if (maxDamageStack != null) {
            components.put("max_damage_stack", maxDamageStack);
        }

        var damage = stack.get(DataComponents.DAMAGE);
        if (damage != null) {
            components.put("damage", damage.intValue());
        }

        var enchant = stack.get(DataComponents.ENCHANTMENTS);
        if (enchant != null) {
            components.put("enchantments", enchant.keySet());
        }
        var tool = stack.get(DataComponents.TOOL);
        if (tool != null) {
            components.put("is_tool", true);
        }
        return components;
    }

    private boolean isWeapon(List<String> tags, Map<String, Object> components) {
        return tags.contains("minecraft:swords") ||
                tags.contains("minecraft:axes") ||
                tags.contains("minecraft:weapons");
    }

    private boolean isFood(Map<String, Object> components) {
        return components.containsKey("food");
    }

    private JsonObject serializeProperties(BlockState state) {
        JsonObject obj = new JsonObject();
        // getValues() returns Stream<Property.Value<?>> in 26.1+
        state.getValues().forEach(propValue -> {
            obj.addProperty(propValue.property().getName(), propValue.valueName());
        });
        return obj;
    }

    private JsonArray serializeShape(VoxelShape shape) {
        JsonArray arr = new JsonArray();
        List<AABB> boxes = shape.toAabbs();
        for (AABB box : boxes) {
            JsonObject o = new JsonObject();
            JsonArray min = new JsonArray();
            JsonArray max = new JsonArray();

            min.add(box.minX);
            min.add(box.minY);
            min.add(box.minZ);

            max.add(box.maxX);
            max.add(box.maxY);
            max.add(box.maxZ);

            o.add("min", min);
            o.add("max", max);
            arr.add(o);
        }
        return arr;
    }
}
