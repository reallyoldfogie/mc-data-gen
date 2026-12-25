package loader

import (
	"encoding/json"
	"fmt"
	"strings"
)

// Components is an item's default data components exactly as the game's
// own codecs serialize them (data/<version>/items/.../*.json
// "default_components"), keyed by component type id
// ("minecraft:tool", ...). The JSON shape of a component can change
// between versions; the typed accessors below normalize the shapes the
// supported versions (1.21.1 - 26.1) actually use, and anything else is
// still available raw.
type Components map[string]json.RawMessage

// Has reports whether the component is present.
func (c Components) Has(id string) bool {
	_, ok := c[id]
	return ok
}

// Decode unmarshals component id into v; ok is false when absent.
func (c Components) Decode(id string, v any) (ok bool, err error) {
	raw, ok := c[id]
	if !ok {
		return false, nil
	}
	if err := json.Unmarshal(raw, v); err != nil {
		return true, fmt.Errorf("decode component %s: %w", id, err)
	}
	return true, nil
}

// Int returns an integer-valued component (minecraft:max_damage,
// minecraft:max_stack_size, ...).
func (c Components) Int(id string) (int, bool) {
	var v int
	ok, err := c.Decode(id, &v)
	return v, ok && err == nil
}

// BlockSet is a registry entry list as the codecs write it: a single
// "#tag" or "ns:id" string, or a list of ids.
type BlockSet []string

func (b *BlockSet) UnmarshalJSON(data []byte) error {
	var one string
	if err := json.Unmarshal(data, &one); err == nil {
		*b = BlockSet{one}
		return nil
	}
	var many []string
	if err := json.Unmarshal(data, &many); err != nil {
		return err
	}
	*b = many
	return nil
}

// ToolRule is one entry of minecraft:tool's rules.
type ToolRule struct {
	Blocks          BlockSet `json:"blocks"`
	Speed           *float64 `json:"speed,omitempty"`
	CorrectForDrops *bool    `json:"correct_for_drops,omitempty"`
}

// ToolComponent is minecraft:tool (all supported versions share this
// shape; can_destroy_blocks_in_creative appears in 1.21.5+).
type ToolComponent struct {
	Rules              []ToolRule `json:"rules"`
	DefaultMiningSpeed *float64   `json:"default_mining_speed,omitempty"`
	DamagePerBlock     *int       `json:"damage_per_block,omitempty"`
}

// Tool returns minecraft:tool.
func (c Components) Tool() (ToolComponent, bool) {
	var t ToolComponent
	ok, err := c.Decode("minecraft:tool", &t)
	return t, ok && err == nil
}

// MiningSpeed is the fastest rule speed (the item's speed on the blocks
// it is made for), or 0 when no rule sets one.
func (t ToolComponent) MiningSpeed() float64 {
	best := 0.0
	for _, r := range t.Rules {
		if r.Speed != nil && *r.Speed > best {
			best = *r.Speed
		}
	}
	return best
}

// MiningTier returns the material tier a vanilla-style tool is limited
// to, read from its "cannot harvest" rule
// (#minecraft:incorrect_for_<tier>_tool, correct_for_drops=false):
// "wooden", "stone", "iron", "diamond", "netherite", "gold", "copper",
// ... ok is false for items without such a rule (shears, swords).
func (t ToolComponent) MiningTier() (string, bool) {
	for _, r := range t.Rules {
		if r.CorrectForDrops == nil || *r.CorrectForDrops || len(r.Blocks) != 1 {
			continue
		}
		b := r.Blocks[0]
		const prefix, suffix = "#minecraft:incorrect_for_", "_tool"
		if strings.HasPrefix(b, prefix) && strings.HasSuffix(b, suffix) {
			return strings.TrimSuffix(strings.TrimPrefix(b, prefix), suffix), true
		}
	}
	return "", false
}

// AttributeModifier is one entry of minecraft:attribute_modifiers.
type AttributeModifier struct {
	// Type is the attribute id normalized to its 1.21.2+ name: 1.21.1's
	// "minecraft:generic.attack_damage" becomes "minecraft:attack_damage".
	Type      string  `json:"type"`
	ID        string  `json:"id"`
	Amount    float64 `json:"amount"`
	Operation string  `json:"operation"`
	// Slot is the equipment slot group ("mainhand", "head", "armor",
	// "any", ...); "any" when the codec omitted it.
	Slot string `json:"slot,omitempty"`
}

// AttributeModifiers returns minecraft:attribute_modifiers. 1.21.1-1.21.4
// write {"modifiers": [...], "show_in_tooltip": ...}; 1.21.5+ write the
// list directly.
func (c Components) AttributeModifiers() []AttributeModifier {
	raw, ok := c["minecraft:attribute_modifiers"]
	if !ok {
		return nil
	}
	var list []AttributeModifier
	if err := json.Unmarshal(raw, &list); err != nil {
		var wrapped struct {
			Modifiers []AttributeModifier `json:"modifiers"`
		}
		if err := json.Unmarshal(raw, &wrapped); err != nil {
			return nil
		}
		list = wrapped.Modifiers
	}
	for i := range list {
		list[i].Type = NormalizeAttributeID(list[i].Type)
		if list[i].Slot == "" {
			list[i].Slot = "any"
		}
	}
	return list
}

// NormalizeAttributeID maps pre-1.21.2 "generic."/"player."/"zombie."
// prefixed attribute ids to their current names.
func NormalizeAttributeID(id string) string {
	ns, path, found := strings.Cut(id, ":")
	if !found {
		ns, path = "minecraft", id
	}
	for _, p := range []string{"generic.", "player.", "zombie.", "horse."} {
		if strings.HasPrefix(path, p) {
			path = strings.TrimPrefix(path, p)
			break
		}
	}
	return ns + ":" + path
}

// AttributeTotal sums the add_value modifiers of attribute (normalized
// id) - e.g. "minecraft:attack_damage" (on top of the player's base 1)
// or "minecraft:armor".
func (c Components) AttributeTotal(attribute string) float64 {
	total := 0.0
	for _, m := range c.AttributeModifiers() {
		if m.Type == attribute && m.Operation == "add_value" {
			total += m.Amount
		}
	}
	return total
}

// EquipSlot returns the slot an item is worn in: minecraft:equippable's
// slot (1.21.2+), or for 1.21.1 (no equippable component) the single
// armor slot its attribute modifiers apply to. ok is false for items
// that aren't worn.
func (c Components) EquipSlot() (string, bool) {
	var eq struct {
		Slot string `json:"slot"`
	}
	if ok, err := c.Decode("minecraft:equippable", &eq); ok && err == nil && eq.Slot != "" {
		return eq.Slot, true
	}
	slot := ""
	for _, m := range c.AttributeModifiers() {
		switch m.Slot {
		case "head", "chest", "legs", "feet", "body":
			if slot != "" && slot != m.Slot {
				return "", false
			}
			slot = m.Slot
		}
	}
	return slot, slot != ""
}

// Enchantability returns minecraft:enchantable's value (1.21.2+). 1.21.1
// has no such component; use the #minecraft:enchantable/* item tags.
func (c Components) Enchantability() (int, bool) {
	var e struct {
		Value int `json:"value"`
	}
	ok, err := c.Decode("minecraft:enchantable", &e)
	return e.Value, ok && err == nil
}

// Fireproof reports fire immunity: minecraft:fire_resistant (1.21.1) or
// minecraft:damage_resistant {types: "#minecraft:is_fire"} (1.21.2+).
func (c Components) Fireproof() bool {
	if c.Has("minecraft:fire_resistant") {
		return true
	}
	var dr struct {
		Types string `json:"types"`
	}
	ok, err := c.Decode("minecraft:damage_resistant", &dr)
	return ok && err == nil && dr.Types == "#minecraft:is_fire"
}
