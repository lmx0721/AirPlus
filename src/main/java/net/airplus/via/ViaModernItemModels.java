package net.airplus.via;

import net.minecraft.client.resources.model.IBakedModel;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.init.Items;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.item.Item;
import net.minecraft.item.ItemAxe;
import net.minecraft.item.ItemHoe;
import net.minecraft.item.ItemPickaxe;
import net.minecraft.item.ItemSpade;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagCompound;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Selects a modern visual only for the server-confirmed Via proxy stack that represents it. */
public final class ViaModernItemModels {
    private static final String NETHERITE_SWORD_SOURCE_ID = "VB|Protocol1_16To1_15_2|id";
    private static final int NETHERITE_SWORD_1_16_ID = 606;
    private static final ModelResourceLocation NETHERITE_SWORD_MODEL =
            new ModelResourceLocation("netherite_sword", "inventory");
    // 1.8 ships this JSON but RenderItem never registers its unobtainable ItemBlock.
    // Modern servers can send that same unmarked native id (60), so no VB marker is present.
    private static final ModelResourceLocation FARMLAND_MODEL =
            new ModelResourceLocation("farmland", "inventory");
    private static final Map<String, Map<Integer, List<Entry>>> CATALOG = loadCatalog("modern-items.json","airplus:modern/[a-z0-9_]+",false);
    private static final Map<String, Map<Integer, List<Entry>>> BLOCK_CATALOG = loadCatalog("modern-block-items.json","airplus:modern_block_items/[a-z0-9_]+",true);

    private ViaModernItemModels() { }

    /**
     * ViaBackwards 1.16 preserves the source item ID when it substitutes the netherite sword with
     * the legacy diamond-sword proxy. Both pieces of identity must match; display names and item
     * names are deliberately ignored so an ordinary diamond sword keeps its native appearance.
     */
    public static boolean isNetheriteSword(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() != Items.diamond_sword) return false;
        NBTTagCompound tag = stack.getTagCompound();
        return tag != null && tag.hasKey(NETHERITE_SWORD_SOURCE_ID, 3)
                && matchesSourceIdentity(Item.getIdFromItem(stack.getItem()), NETHERITE_SWORD_SOURCE_ID,
                tag.getInteger(NETHERITE_SWORD_SOURCE_ID));
    }

    static boolean matchesSourceIdentity(int proxyItemId, String sourceIdKey, int sourceItemId) {
        return proxyItemId == Item.getIdFromItem(Items.diamond_sword)
                && NETHERITE_SWORD_SOURCE_ID.equals(sourceIdKey)
                && sourceItemId == NETHERITE_SWORD_1_16_ID;
    }

    /** Modern item name (e.g. "netherite_axe", "totem_of_undying") for Via proxy stacks, else null. */
    public static String modernItemName(ItemStack stack) {
        if (isNetheriteSword(stack)) return "netherite_sword";
        Entry entry = entry(stack);
        if (entry == null) return null;
        String path = entry.model.getResourcePath();
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    /**
     * 1.9+ base attack damage of a weapon/tool; -1 when the item is not a weapon/tool.
     * Handles Via proxy items (netherite) as well as native legacy items whose 1.8 stats differ.
     */
    public static float modernBaseAttackDamage(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return -1F;

        String type = null;
        String material = null;
        String modernName = modernItemName(stack);
        if (modernName != null) {
            if ("trident".equals(modernName)) return 9F;
            int separator = modernName.lastIndexOf('_');
            if (separator > 0) {
                material = modernName.substring(0, separator);
                type = modernName.substring(separator + 1);
            }
        } else {
            Item item = stack.getItem();
            if (item instanceof ItemSword) type = "sword";
            else if (item instanceof ItemAxe) type = "axe";
            else if (item instanceof ItemPickaxe) type = "pickaxe";
            else if (item instanceof ItemSpade) type = "shovel";
            else if (item instanceof ItemHoe) type = "hoe";
            if (type == null) return -1F;

            switch (item.getMaxDamage()) {
                case 32: material = "golden"; break;
                case 59: material = "wooden"; break;
                case 131: material = "stone"; break;
                case 250: material = "iron"; break;
                case 1561: material = "diamond"; break;
                default: return -1F;
            }
        }
        if (type == null || material == null) return -1F;
        if ("wood".equals(material)) material = "wooden";
        if ("gold".equals(material)) material = "golden";

        if ("sword".equals(type)) {
            switch (material) {
                case "wooden": case "golden": return 4F;
                case "stone": return 5F;
                case "iron": return 6F;
                case "diamond": return 7F;
                case "netherite": return 8F;
            }
        } else if ("axe".equals(type)) {
            switch (material) {
                case "wooden": case "golden": return 7F;
                case "stone": case "iron": case "diamond": return 9F;
                case "netherite": return 10F;
            }
        } else if ("pickaxe".equals(type)) {
            switch (material) {
                case "wooden": case "golden": return 2F;
                case "stone": return 3F;
                case "iron": return 4F;
                case "diamond": return 5F;
                case "netherite": return 6F;
            }
        } else if ("shovel".equals(type)) {
            switch (material) {
                case "wooden": case "golden": return 2.5F;
                case "stone": return 3.5F;
                case "iron": return 4.5F;
                case "diamond": return 5.5F;
                case "netherite": return 6.5F;
            }
        } else if ("hoe".equals(type)) {
            switch (material) {
                case "wooden": case "golden": case "stone": case "iron": case "diamond": case "netherite":
                    return 1F;
            }
        }
        return -1F;
    }

    /** 1.9+ attack damage including modern Sharpness bonus, or -1 if not a weapon. */
    public static float modernAttackDamage(ItemStack stack) {
        float damage = modernBaseAttackDamage(stack);
        if (damage < 0F) return -1F;
        int sharpness = EnchantmentHelper.getEnchantmentLevel(Enchantment.sharpness.effectId, stack);
        if (sharpness > 0) damage += 0.5F * sharpness + 0.5F;
        return damage;
    }

    /** Returns null for native mesher registrations, except the unregistered farmland item. */
    public static ModelResourceLocation modelLocation(ItemStack stack) {
        Entry entry = entry(stack);
        return entry != null ? entry.model : isNativeFarmland(stack) ? FARMLAND_MODEL
                : isNetheriteSword(stack) ? NETHERITE_SWORD_MODEL : null;
    }

    private static boolean isNativeFarmland(ItemStack stack) {
        return stack != null && stack.stackSize > 0
                && stack.getItem() == Item.getItemFromBlock(net.minecraft.init.Blocks.farmland);
    }

    /** Forge's custom variant list replaces the default list, so keep the original model too. */
    public static void registerModelVariants() {
        // One single-variant carrier preloads all models into the shared ModelManager. Registering
        // them on every proxy would replace vanilla's fish/dye/potion metadata-variant lists.
        List<String> models = new ArrayList<String>();
        models.add("diamond_sword");
        models.add("netherite_sword");
        models.add("farmland");
        for (String variant : new String[]{"crossbow_pulling_0", "crossbow_pulling_1",
                "crossbow_pulling_2", "crossbow_arrow", "crossbow_firework"})
            models.add("airplus:modern/" + variant);
        for (ModelResourceLocation location : modernLocations()) {
            String name = location.getResourceDomain() + ":" + location.getResourcePath();
            if (!models.contains(name)) models.add(name);
        }
        ModelBakery.addVariantName(Items.diamond_sword, models.toArray(new String[models.size()]));
    }

    /** The same preloaded variants also participate in resource-pack-aware texture baking. */
    static List<ModelResourceLocation> modernLocations() {
        java.util.Set<ModelResourceLocation> result = new java.util.LinkedHashSet<ModelResourceLocation>();
        result.add(NETHERITE_SWORD_MODEL);
        for (String variant : new String[]{"crossbow_pulling_0", "crossbow_pulling_1",
                "crossbow_pulling_2", "crossbow_arrow", "crossbow_firework"})
            result.add(new ModelResourceLocation("airplus:modern/" + variant, "inventory"));
        for (Entry entry : allEntries(CATALOG)) {
            entry.locations(result);
            if (entry.model.getResourcePath().endsWith("_spear"))
                result.add(new ModelResourceLocation(entry.model.getResourceDomain() + ":" + entry.model.getResourcePath() + "_in_hand", "inventory"));
        }
        for (Entry entry : allEntries(BLOCK_CATALOG)) entry.locations(result);
        return new ArrayList<ModelResourceLocation>(result);
    }

    /** Resolves the modern visual after native selection; never calls the mesher recursively. */
    public static IBakedModel selectModel(ItemStack stack, ModelManager manager, IBakedModel ordinary) {
        Entry entry = entry(stack);
        ModelResourceLocation location = entry != null ? entry.model
                : isNativeFarmland(stack) ? FARMLAND_MODEL
                : isNetheriteSword(stack) ? NETHERITE_SWORD_MODEL : null;
        if (location == null || manager == null) return ordinary;
        IBakedModel modern = manager.getModel(location);
        if (modern == null || modern == manager.getMissingModel()) return ordinary;
        if (modern instanceof net.minecraftforge.client.model.ISmartItemModel) {
            modern = ((net.minecraftforge.client.model.ISmartItemModel) modern).handleItemState(stack);
        }
        if (modern == null || modern == manager.getMissingModel()) return ordinary;
        return entry == null ? modern : entry.untinted(modern);
    }

    /** Resolves after RenderItem's native bow substitutions, including the offhand use state. */
    public static IBakedModel selectEntityModel(ItemStack stack, EntityLivingBase entity,
                                                ModelManager manager, IBakedModel ordinary) {
        if (ViaModernItemUsePhysics.isSpear(stack)) {
            ModelResourceLocation location = modelLocation(stack);
            if (location == null) return ordinary;
            IBakedModel model = manager.getModel(new ModelResourceLocation(location.getResourceDomain() + ":"
                    + location.getResourcePath() + "_in_hand", "inventory"));
            return model == null || model == manager.getMissingModel() ? ordinary : ViaUntintedItemModel.wrap(model);
        }
        if (!ViaModernItemUsePhysics.isCrossbow(stack)) return ordinary;
        String variant = crossbowVariant(stack, activeUseTicks(entity, stack));
        IBakedModel model = manager.getModel(new ModelResourceLocation("airplus:modern/" + variant, "inventory"));
        return model == null || model == manager.getMissingModel() ? ordinary : ViaUntintedItemModel.wrap(model);
    }

    /** Stack identity alone is insufficient: drawing the other hand must leave this weapon idle. */
    static int activeUseTicks(EntityLivingBase entity, ItemStack stack) {
        if (!(entity instanceof EntityPlayer)) return 0;
        EntityPlayer player = (EntityPlayer) entity;
        boolean offhand = ViaOffhandState.using(player) && ViaOffhandState.get(player) == stack;
        ItemStack active = offhand ? stack : player.getItemInUse();
        if (active != stack || ViaOffhandState.using(player) && !offhand) return 0;
        int remaining = offhand ? ViaOffhandState.useTicks(player) : player.getItemInUseCount();
        return remaining > 0 ? Math.max(0, ViaModernItemUsePhysics.continuousUseDuration(stack) - remaining) : 0;
    }

    static String crossbowVariant(ItemStack stack, int useTicks) {
        if (ViaModernItemUsePhysics.isChargedCrossbow(stack)) {
            NBTTagCompound tag = stack.getTagCompound();
            NBTTagList projectiles = tag.getTagList("ChargedProjectiles", 10);
            for (int i = 0; i < projectiles.tagCount(); ++i) {
                String id = projectiles.getCompoundTagAt(i).getString("id");
                if ("minecraft:firework_rocket".equals(id) || "minecraft:fireworks".equals(id))
                    return "crossbow_firework";
            }
            return "crossbow_arrow";
        }
        if (useTicks <= 0) return "crossbow";
        // Vanilla crossbows charge in 25 ticks (Quick Charge subtracts five per level).
        int charge = crossbowChargeDuration(stack);
        float progress = useTicks / (float) charge;
        return progress >= 1F ? "crossbow_pulling_2" : progress >= .58F
                ? "crossbow_pulling_1" : "crossbow_pulling_0";
    }

    public static int crossbowChargeDuration(ItemStack stack) {
        return Math.max(1, 25 - 5 * quickCharge(stack));
    }

    private static int quickCharge(ItemStack stack) {
        NBTTagCompound tag = stack.getTagCompound();
        if (tag == null) return 0;
        // ViaBackwards backs up enchantments unknown to 1.8 instead of inventing native ids.
        int level = 0;
        for (String key : tag.getKeySet()) if (key.equals("Enchantments") || key.endsWith("|Enchantments")) {
            NBTTagList enchants = tag.getTagList(key, 10);
            for (int i = 0; i < enchants.tagCount(); ++i) {
                NBTTagCompound enchant = enchants.getCompoundTagAt(i);
                if ("minecraft:quick_charge".equals(enchant.getString("id")))
                    level = Math.max(level, Math.min(5, enchant.getInteger("lvl")));
            }
        }
        return level;
    }

    static int catalogSize() { return allEntries(CATALOG).size(); }

    static int blockCatalogSize() { return allEntries(BLOCK_CATALOG).size(); }

    private static List<Entry> allEntries(Map<String,Map<Integer,List<Entry>>> catalog) {
        List<Entry> result = new ArrayList<Entry>();
        for (Map<Integer,List<Entry>> group : catalog.values())
            for (List<Entry> entries : group.values()) result.addAll(entries);
        return result;
    }

    /** Block-entity items use the exported world mesh plus the exact item-space correction. */
    static void bakeSpecialBlockItems(net.minecraftforge.client.event.ModelBakeEvent event) {
        for (Entry entry : allEntries(BLOCK_CATALOG)) {
            bakeSpecialBlockItem(event, entry);
            for (Entry variant : entry.cases) bakeSpecialBlockItem(event, variant);
        }
    }

    private static void bakeSpecialBlockItem(net.minecraftforge.client.event.ModelBakeEvent event, Entry entry) {
        if (entry.specialState < 0) return;
        IBakedModel source = ViaModernSpecialBlockVisuals.itemSource(entry.specialState);
        if (source == null) return;
        try {
            net.minecraft.util.ResourceLocation file = new net.minecraft.util.ResourceLocation(entry.model.getResourceDomain(),
                    "models/item/" + entry.model.getResourcePath() + ".json");
            net.minecraft.client.renderer.block.model.ItemCameraTransforms transforms;
            try (InputStream stream = net.minecraft.client.Minecraft.getMinecraft().getResourceManager().getResource(file).getInputStream()) {
                transforms = net.minecraft.client.renderer.block.model.ModelBlock.deserialize(
                        new InputStreamReader(stream, StandardCharsets.UTF_8)).getAllTransforms();
            }
            event.modelRegistry.putObject(entry.model,
                    ViaModernBlockItemModel.special(source, transforms, entry.tints, entry.specialTransform));
        } catch (Exception failure) {
            org.apache.logging.log4j.LogManager.getLogger("AirPlus/Via").warn("Could not bake modern block item " + entry.model, failure);
        }
    }

    private static Entry entry(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() == null) return null;
        NBTTagCompound tag = stack.getTagCompound();
        if (tag == null) return null;
        int proxyId = Item.getIdFromItem(stack.getItem());
        Entry block = entry(BLOCK_CATALOG, stack, tag, proxyId);
        Entry ordinary = entry(CATALOG, stack, tag, proxyId);
        if (block == null) return ordinary;
        if (ordinary == null) return block;
        // Several old generated-item entries are also BlockItems (for example copper torches).
        // Preserve their shipped model when both catalogs describe the same protocol generation.
        return block.priority > ordinary.priority || block.priority == ordinary.priority && block.property != null ? block : ordinary;
    }

    private static Entry entry(Map<String,Map<Integer,List<Entry>>> catalog, ItemStack stack, NBTTagCompound tag, int proxyId) {
        Entry best = null;
        int score = -1;
        boolean ambiguous = false;
        for (Map.Entry<String,Map<Integer,List<Entry>>> group : catalog.entrySet()) {
            if (!tag.hasKey(group.getKey(), 3)) continue;
            List<Entry> choices = group.getValue().get(tag.getInteger(group.getKey()));
            if (choices == null) continue;
            for (Entry candidate : choices) {
                if (candidate.proxyId != proxyId || candidate.matchData && stack.getItemDamage() != candidate.proxyData
                        || !candidate.identityMatches(tag)) continue;
                int specificity = candidate.identity.size();
                if (best == null || candidate.priority > best.priority || candidate.priority == best.priority && specificity > score) {
                    best = candidate; score = specificity; ambiguous = false;
                } else if (candidate.priority == best.priority && specificity == score && !best.model.equals(candidate.model)) ambiguous = true;
            }
        }
        return best == null || ambiguous ? null : best.select(tag);
    }

    private static Map<String,Map<Integer,List<Entry>>> loadCatalog(String resource, String modelPattern, boolean blockItem) {
        Map<String,Map<Integer,List<Entry>>> result = new LinkedHashMap<String,Map<Integer,List<Entry>>>();
        try (InputStream stream = ViaModernItemModels.class.getClassLoader().getResourceAsStream("assets/airplus/via/" + resource)) {
            if (stream == null) return result;
            JsonObject root = new JsonParser().parse(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.get("schema").getAsInt() != 1) throw new IllegalArgumentException("Unknown catalog schema");
            for (JsonElement value : root.getAsJsonArray("items")) {
                JsonObject item = value.getAsJsonObject();
                String key = item.get("sourceKey").getAsString();
                if (!(key.startsWith("VB|") || key.startsWith("VR|")) || !key.endsWith("|id"))
                    throw new IllegalArgumentException("Invalid modern source identity");
                Map<Integer,List<Entry>> group = result.get(key);
                if (group == null) { group = new LinkedHashMap<Integer,List<Entry>>(); result.put(key, group); }
                int id = item.get("sourceId").getAsInt();
                List<Entry> entries = group.get(id);
                if (entries == null) { entries = new ArrayList<Entry>(); group.put(id, entries); }
                Entry entry = new Entry(item, null, blockItem, modelPattern);
                entry.identity.put(key, id);
                if (blockItem && item.has("wireNbt") && !item.get("wireNbt").isJsonNull()) {
                    // Only reversible numeric protocol backups establish identity. Never use display names or Lore.
                    NBTTagCompound wire = net.minecraft.nbt.JsonToNBT.getTagFromJson(item.get("wireNbt").getAsString());
                    for (String marker : wire.getKeySet())
                        if ((marker.startsWith("VB|") || marker.startsWith("VR|"))
                                && (marker.endsWith("|id") || marker.endsWith("|data")) && wire.hasKey(marker, 99))
                            entry.identity.put(marker, wire.getInteger(marker));
                }
                for (Entry existing : entries)
                    if (existing.proxyId == entry.proxyId && existing.proxyData == entry.proxyData
                            && existing.matchData == entry.matchData && existing.identity.equals(entry.identity))
                        throw new IllegalArgumentException("Duplicate modern item identity: " + entry.model);
                entries.add(entry);
            }
        } catch (Exception failure) {
            result.clear();
            org.apache.logging.log4j.LogManager.getLogger("AirPlus/Via").warn("Could not load modern item catalog " + resource, failure);
        }
        return result;
    }

    private static final class Entry {
        final int proxyId, proxyData, priority;
        final boolean matchData, blockItem;
        final ModelResourceLocation model;
        final int specialState;
        final int[] tints;
        final float[] specialTransform;
        final Map<String,Integer> identity = new LinkedHashMap<String,Integer>();
        final List<Entry> cases = new ArrayList<Entry>();
        final String property;
        final List<String> values = new ArrayList<String>();
        IBakedModel source, visual;

        Entry(JsonObject data, Entry parent, boolean blockItem, String modelPattern) {
            String name = data.get("model").getAsString();
            if (!name.matches(modelPattern)) throw new IllegalArgumentException("Invalid modern item model " + name);
            this.model = new ModelResourceLocation(name, "inventory");
            this.proxyId = parent == null ? data.get("proxyId").getAsInt() : parent.proxyId;
            this.proxyData = parent == null ? data.get("proxyData").getAsInt() : parent.proxyData;
            // The original ViaRewind 1.9 rows predate the serverVersion catalog field.
            this.priority = parent != null ? parent.priority : data.has("serverVersion") ? data.get("serverVersion").getAsInt()
                    : com.viaversion.viaversion.api.protocol.version.ProtocolVersion.v1_9.getVersion();
            this.matchData = parent == null ? data.has("matchData") && data.get("matchData").getAsBoolean() : parent.matchData;
            this.blockItem = blockItem;
            this.specialState = data.has("specialState") ? data.get("specialState").getAsInt() : -1;
            com.google.gson.JsonArray colours = data.has("tints") ? data.getAsJsonArray("tints") : null;
            tints = new int[colours == null ? 0 : colours.size()];
            for (int i = 0; i < tints.length; i++) tints[i] = colours.get(i).getAsInt();
            if (data.has("specialTransform")) {
                com.google.gson.JsonArray matrix = data.getAsJsonArray("specialTransform");
                if (matrix.size() != 16) throw new IllegalArgumentException("Expected a 4x4 special item transform");
                specialTransform = new float[16];
                for (int i = 0; i < 16; i++) {
                    specialTransform[i] = matrix.get(i).getAsFloat();
                    if (!Float.isFinite(specialTransform[i])) throw new IllegalArgumentException("Nonfinite special item transform");
                }
            } else specialTransform = null;
            property = data.has("property") ? data.get("property").getAsString() : null;
            if (data.has("values")) for (JsonElement value : data.getAsJsonArray("values")) values.add(value.getAsString());
            if (data.has("caseModels")) for (JsonElement value : data.getAsJsonArray("caseModels"))
                cases.add(new Entry(value.getAsJsonObject(), this, blockItem, modelPattern));
        }

        boolean identityMatches(NBTTagCompound tag) {
            for (Map.Entry<String,Integer> marker : identity.entrySet())
                if (!tag.hasKey(marker.getKey(), 99) || tag.getInteger(marker.getKey()) != marker.getValue()) return false;
            return true;
        }

        Entry select(NBTTagCompound tag) {
            NBTTagCompound state = tag.getCompoundTag("BlockStateTag");
            for (Entry variant : cases)
                if (variant.property != null && state.hasKey(variant.property, 8)
                        && variant.values.contains(state.getString(variant.property))) return variant;
            return this;
        }

        void locations(java.util.Set<ModelResourceLocation> result) {
            result.add(model);
            for (Entry variant : cases) variant.locations(result);
        }

        IBakedModel untinted(IBakedModel model) {
            if (source != model) {
                visual = blockItem ? ViaModernBlockItemModel.wrap(model, tints) : ViaUntintedItemModel.wrap(model);
                source = model;
            }
            return visual;
        }
    }
}
