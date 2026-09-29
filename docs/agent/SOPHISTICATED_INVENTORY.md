# Sophisticated Storage Inventory Coverage

Sophisticated Storage upgrade tabs keep their synchronized slots outside the inherited
`AbstractContainerMenu.slots` list, so plain slot enumeration misses them (report `5d210d2f`).
`inventory.inspect`, both inventory fingerprints and guarded `inventory.click` share one
internal, dependency-optional adapter (`SophisticatedCraftingSlots`) that exposes only the
open crafting upgrade tab.

## Allowlisted API

Verified against Sophisticated Core 0.6.4 / Sophisticated Storage 0.9.8 on Minecraft 1.18.2.
Nothing is linked at compile time; all lookups are fixed names, public zero-argument methods,
cached per class. No bridge action, parameter or class name is exposed for reflection.

- Menu hierarchy must be exactly
  `net.p3pp3rf1y.sophisticatedstorage.common.gui.StorageContainerMenu` (or a subclass) directly
  extending `net.p3pp3rf1y.sophisticatedcore.common.gui.StorageContainerMenuBase`, which directly
  extends `AbstractContainerMenu`.
- `StorageContainerMenuBase.getOpenContainer(): Optional` and `getTotalSlotsNumber(): int`.
- The open container class must be exactly
  `net.p3pp3rf1y.sophisticatedcore.upgrades.crafting.CraftingUpgradeContainer`, using
  `isOpen(): boolean`, `getSlots(): List` and `getRecipeSlots(): List`.

## Validation

Extra slots are exposed only when all of these hold; otherwise none are exposed:

- The tab is open and has exactly 10 slots, 9 of which are its recipe slots (inputs); the
  remaining slot is the result.
- Every entry is a `Slot` with a unique identity and a unique `Slot.index`, is not one of the base
  `menu.slots`, has `0 <= index < getTotalSlotsNumber()` without colliding with any
  validated base slot ID, and
  `menu.getSlot(index)` returns the same object.
- Every slot is visible (`x > -1000` and active). Fully hidden tabs report `tab_closed`; partially
  hidden tabs report `unavailable`.

Slot IDs are always read from `Slot.index`; offsets are never derived and no index is probed.

## Base slot IDs

Sophisticated menus keep some synchronized storage slots (for example remembered/no-sort slots)
out of `menu.slots`, so a slot's list position can differ from the wire ID a click sends. For
every menu extending `StorageContainerMenuBase`, base slots are therefore reported, fingerprinted
and clicked by their `Slot.index`, after checking that IDs are unique and `menu.getSlot(index)`
returns the listed slot. If that check fails the slots stay listed, coverage reports
`unavailable` with `clicks disabled`, and guarded clicks on the menu are refused. Other menus keep
list-position IDs, which equal `Slot.index` for vanilla menus.
Item NBT is not inspected by the adapter.

## Reported coverage

Snapshots carry `slotCoverage` (`adapter`, `status`, `reason`, `extraSlots`); compact output
includes it only when applicable. Statuses:

| Status | Meaning |
| --- | --- |
| `not_applicable` | Not a Sophisticated menu; output and fingerprint are unchanged. |
| `no_open_tab` | Sophisticated storage menu with no upgrade tab open. |
| `tab_closed` | Crafting tab exists but its slots are hidden. |
| `unsupported_tab` | Another upgrade tab is open; its slots are not exposed. |
| `exposed` | The 9 inputs (`crafting_input`) and result (`crafting_output`) are listed after the base slots by ascending ID. |
| `unavailable` | Unknown hierarchy, missing or changed API, or failed validation; base slots are still reported. |

For applicable menus the fingerprint also hashes the coverage status and count, so opening,
closing or changing the grid invalidates earlier fingerprints. Guarded clicks accept extra IDs
only when the current resolution exposes them, and keep the menu ID, fingerprint, item, count and
carried-item guards.

## Limits

Sophisticated Backpacks menus, other upgrade tabs and other mod layouts remain unavailable until
separately verified and allowlisted.
