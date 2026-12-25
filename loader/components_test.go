package loader

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func components(t *testing.T, js string) Components {
	t.Helper()
	var c Components
	if err := json.Unmarshal([]byte(js), &c); err != nil {
		t.Fatal(err)
	}
	return c
}

// Shapes as the 1.21.1 codecs write them.
const ironPickaxe1211 = `{
  "minecraft:attribute_modifiers": {"modifiers": [
    {"type": "minecraft:generic.attack_damage", "id": "minecraft:base_attack_damage", "amount": 3.0, "operation": "add_value", "slot": "mainhand"},
    {"type": "minecraft:generic.attack_speed", "id": "minecraft:base_attack_speed", "amount": -2.8, "operation": "add_value", "slot": "mainhand"}
  ]},
  "minecraft:max_damage": 250,
  "minecraft:max_stack_size": 1,
  "minecraft:tool": {"rules": [
    {"blocks": "#minecraft:incorrect_for_iron_tool", "correct_for_drops": false},
    {"blocks": "#minecraft:mineable/pickaxe", "speed": 6.0, "correct_for_drops": true}
  ], "damage_per_block": 1}
}`

// Shapes as 1.21.5+ write them (attribute_modifiers is a bare list).
const netheriteHelmet1215 = `{
  "minecraft:attribute_modifiers": [
    {"type": "minecraft:armor", "id": "minecraft:armor.helmet", "amount": 3.0, "operation": "add_value", "slot": "head"},
    {"type": "minecraft:armor_toughness", "id": "minecraft:armor.helmet", "amount": 3.0, "operation": "add_value", "slot": "head"},
    {"type": "minecraft:knockback_resistance", "id": "minecraft:armor.helmet", "amount": 0.1, "operation": "add_value", "slot": "head"}
  ],
  "minecraft:damage_resistant": {"types": "#minecraft:is_fire"},
  "minecraft:enchantable": {"value": 15},
  "minecraft:equippable": {"slot": "head", "equip_sound": "minecraft:item.armor.equip_netherite"},
  "minecraft:max_damage": 407
}`

func TestToolComponent(t *testing.T) {
	c := components(t, ironPickaxe1211)
	tool, ok := c.Tool()
	if !ok {
		t.Fatal("no tool")
	}
	if tier, ok := tool.MiningTier(); !ok || tier != "iron" {
		t.Fatalf("tier = %q %v, want iron", tier, ok)
	}
	if s := tool.MiningSpeed(); s != 6 {
		t.Fatalf("speed = %v", s)
	}
	if md, ok := c.Int("minecraft:max_damage"); !ok || md != 250 {
		t.Fatalf("max_damage = %v %v", md, ok)
	}
	if _, ok := components(t, `{"minecraft:tool": {"rules": [{"blocks": ["minecraft:cobweb"], "speed": 15.0, "correct_for_drops": true}]}}`).Tool(); !ok {
		t.Fatal("list-form blocks not decoded")
	}
}

func TestAttributeModifiersBothShapes(t *testing.T) {
	old := components(t, ironPickaxe1211)
	if got := old.AttributeTotal("minecraft:attack_damage"); got != 3 {
		t.Fatalf("1.21.1 attack damage = %v (generic. prefix not normalized?)", got)
	}
	if _, ok := old.EquipSlot(); ok {
		t.Fatal("a pickaxe is not worn")
	}
	helmet := components(t, netheriteHelmet1215)
	if got := helmet.AttributeTotal("minecraft:armor"); got != 3 {
		t.Fatalf("armor = %v", got)
	}
	if slot, ok := helmet.EquipSlot(); !ok || slot != "head" {
		t.Fatalf("slot = %q %v", slot, ok)
	}
	if v, ok := helmet.Enchantability(); !ok || v != 15 {
		t.Fatalf("enchantability = %v %v", v, ok)
	}
	if !helmet.Fireproof() || old.Fireproof() {
		t.Fatal("fireproof")
	}
	if !components(t, `{"minecraft:fire_resistant": {}}`).Fireproof() {
		t.Fatal("1.21.1 fire_resistant")
	}
	// 1.21.1 armor: no equippable, slot from the modifiers.
	oldHelmet := components(t, `{"minecraft:attribute_modifiers": {"modifiers": [{"type": "minecraft:generic.armor", "id": "minecraft:armor.helmet", "amount": 2.0, "operation": "add_value", "slot": "head"}]}}`)
	if slot, ok := oldHelmet.EquipSlot(); !ok || slot != "head" {
		t.Fatalf("1.21.1 slot = %q %v", slot, ok)
	}
}

func TestNormalizeAttributeID(t *testing.T) {
	for in, want := range map[string]string{
		"minecraft:generic.attack_damage":    "minecraft:attack_damage",
		"minecraft:player.block_break_speed": "minecraft:block_break_speed",
		"minecraft:armor":                    "minecraft:armor",
		"generic.max_health":                 "minecraft:max_health",
	} {
		if got := NormalizeAttributeID(in); got != want {
			t.Errorf("%s -> %s, want %s", in, got, want)
		}
	}
}

func TestLoadEnchantmentsFile(t *testing.T) {
	path := filepath.Join(t.TempDir(), "enchantments.json")
	js := `[{"id": "minecraft:looting", "max_level": 3, "is_curse": false, "tags": ["minecraft:non_treasure"],
	  "definition": {"description": {"translate": "enchantment.minecraft.looting"}, "supported_items": "#minecraft:enchantable/sword",
	    "weight": 2, "max_level": 3, "min_cost": {"base": 15, "per_level_above_first": 9}, "max_cost": {"base": 65, "per_level_above_first": 9},
	    "anvil_cost": 4, "slots": ["mainhand"], "effects": {}}},
	 {"id": "minecraft:binding_curse", "max_level": 1, "is_curse": true, "tags": ["minecraft:curse"],
	  "definition": {"supported_items": "#minecraft:enchantable/equippable", "weight": 1, "max_level": 1, "anvil_cost": 8, "slots": ["armor"]}}]`
	if err := os.WriteFile(path, []byte(js), 0o644); err != nil {
		t.Fatal(err)
	}
	m, err := LoadEnchantmentsFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if !m["minecraft:binding_curse"].IsCurse || m["minecraft:looting"].MaxLevel != 3 {
		t.Fatalf("%+v", m)
	}
	d, err := m["minecraft:looting"].ParseDefinition()
	if err != nil || d.SupportedItems[0] != "#minecraft:enchantable/sword" || d.Slots[0] != "mainhand" {
		t.Fatalf("%+v %v", d, err)
	}
}
