package loader

import (
	"encoding/json"
	"fmt"
	"os"
)

// EnchantmentRecord is one entry of data/<version>/enchantments.json: the
// enchantment registry as the server loaded it (data-driven, so it can
// differ by version and by datapack).
type EnchantmentRecord struct {
	ID       string   `json:"id"`
	MaxLevel int      `json:"max_level"`
	IsCurse  bool     `json:"is_curse"`
	Tags     []string `json:"tags"`
	// Definition is the enchantment serialized by its own codec
	// (description, supported_items, weight, max_level, costs, slots,
	// exclusive_set, effects, ...).
	Definition json.RawMessage `json:"definition"`
}

// EnchantmentDefinition is the commonly used subset of Definition.
type EnchantmentDefinition struct {
	SupportedItems BlockSet        `json:"supported_items"`
	PrimaryItems   BlockSet        `json:"primary_items,omitempty"`
	ExclusiveSet   BlockSet        `json:"exclusive_set,omitempty"`
	Weight         int             `json:"weight"`
	MaxLevel       int             `json:"max_level"`
	AnvilCost      int             `json:"anvil_cost"`
	Slots          []string        `json:"slots"`
	Effects        json.RawMessage `json:"effects,omitempty"`
}

// ParseDefinition decodes Definition's common fields.
func (r EnchantmentRecord) ParseDefinition() (EnchantmentDefinition, error) {
	var d EnchantmentDefinition
	if len(r.Definition) == 0 || string(r.Definition) == "null" {
		return d, fmt.Errorf("enchantment %s: no definition", r.ID)
	}
	if err := json.Unmarshal(r.Definition, &d); err != nil {
		return d, fmt.Errorf("enchantment %s: %w", r.ID, err)
	}
	return d, nil
}

// LoadEnchantmentsFile loads data/<version>/enchantments.json keyed by id.
func LoadEnchantmentsFile(path string) (map[string]EnchantmentRecord, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, fmt.Errorf("read %s: %w", path, err)
	}
	var records []EnchantmentRecord
	if err := json.Unmarshal(data, &records); err != nil {
		return nil, fmt.Errorf("unmarshal %s: %w", path, err)
	}
	out := make(map[string]EnchantmentRecord, len(records))
	for _, r := range records {
		out[r.ID] = r
	}
	return out, nil
}
