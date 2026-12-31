# RS Integration User Guide

**English** | [简体中文](README_zh.md) · [Project overview](../../README.md)

For Minecraft 1.20.1 / Forge 47+. This guide covers features, supported machines, controls, configuration, and diagnostics. See the [project overview](../../README.md) for the RSI version, requirements, build instructions, and license.

[Features](#features) · [Quick Start](#quick-start) · [Controls](#controls) · [Compatibility](#compatibility) · [Developer API](#developer-api) · [Configuration](#configuration) · [Diagnostics](#diagnostics)

## Features

### Recursive crafting

- Start from JEI or EMI and preview the graph, required steps, available/missing materials, alternatives, probability estimates, and repeat count before starting.
- Choose player inventory, the selected storage network, and Sophisticated Backpacks independently under **Material sources** at the bottom of the plan; all are enabled by default. Choices are saved and govern planning, stock counts, and actual extraction.
- Follows recipes through crafting tables, machines, trades, and inventory-only crafting using the selected sources. RS and BD networks are resolved separately; their balances are never added together.
- Handles alternatives, probabilistic ingredients, multi-output recipes, byproducts, remainders, container transformations, and fluid-container recipes. Input buffering and batch conversion reduce repeated dispatch for supported machines.
- DAG execution, reservations, machine/capture leases, input buffers, and output accounting keep materials conserved across recursion, cancellation, unloaded machines, disconnects, and failures.
- Returns outputs, containers, and unused materials where supported. Unplaceable fluids become refund vouchers; `/rsi_fluid_refund` restores vouchers held after an inventory-full or offline event. Ordinary item refunds created while the player is offline are saved with the world, claimed automatically on login, and recoverable with `/rsi_item_refund`.
- Shows progress with `P`; cancel from the progress screen or with `/rsi cancel`.

### Workbench-style instant batching

| Execution contract | Current integrations | Execution boundary |
|---|---|---|
| Stable vanilla batches | Shaped/shapeless crafting and stonecutter recipes | Uses real `assemble/getRemainingItems`; one operation represents the remaining stable executions, with results split at `Integer.MAX_VALUE` |
| Bounded simulated assembly | SlashBlade workbench recipes, Apotheosis Fletching/Gem Cutting, Iron's Spellbooks Scroll Forge/Arcane Anvil, Apprentice Codex Spellcaster Workbench, ISS CSW Spell Forge, Eidolon Worktable, Biomancy Bio-Forge, eligible Avaritia compressed/extreme tables, and Malum Runic Workbench | No native processing tick, but real assembly or machine state still matters; at most 64 executions per batch |
| Direct logical settlement | RSI fluid-container conversion, Lychee deterministic item-inside recipes, Immortaler's Delight Hot Spring, Malum Void Favor, and Farming for Blockheads Market | The handler explicitly declares deterministic costs and results. One operation can represent the remaining executions; `craftingVirtualExchangeBatchLimit=0` adds no extra cap, while a positive value bounds each batch |

Products beyond one `ItemStack.getCount()` are emitted as multiple real stacks instead of being silently saturated or discarded.

These contracts are selected explicitly by `InstantRecipePolicy`; an apparently instant machine is never promoted to direct multiplication by name or tick speed alone. Lossless catalysts and reusable tools use the normal material-role contract: they are reserved once per worker/batch and returned after successful settlement.

Batch splitting, machine input buffering, and multi-machine parallelism remain separate capabilities. EAEP-style `64 + 64 + remainder` slicing decides how a request is divided, `InputBufferContract` decides what one physical machine can hold, and `BatchConcurrencyCapabilities` decides whether operations may run concurrently.

### Machine access

- Bind machines with a Network Linker, `Alt` + right-click, or `;` to scan nearby machines; broken links are cleaned up automatically.
- Use the terminal sidebar button to browse only machines that have a GUI and open them directly. The `P` control center lists all bound machines: `X` removes a binding and right-click toggles automatic crafting. Favourite GUI machines remain available in the terminal shortcut strip.
- Rename a bound machine with the pencil button on its card; the name is saved with the binding and shown in favourites. Clear the name to restore the original.
- Multiple compatible machines can share repeated work, while per-machine operation limits and leases prevent overlapping automation.
- Custom-GUI bindings cover machines that can be opened remotely even without recipe automation.
- Respects FTB Chunks/Cadmus claims, never force-loads distant chunks, rate-limits remote GUI requests, and revalidates every server-side action.

### Resonant containers

- The Resonant Mana Pool extends Botania's native `ManaPoolBlockEntity`, preserving dropped-item manual infusion, sparks, receivers, output mode, and native mana rendering.
- The Resonant Source Tank extends Ars Nouveau's native `SourceJarTile`, so relays, splitters, and source consumers use the normal Ars transfer path instead of recipe-specific patches.
- Holding `ars_nouveau:creative_source_jar` or `botania:creative_pool` and right-clicking a magic resource row deposits one configured creative batch, default `2,100,000,000`, without consuming the creative item. RS and BD both accept only the capacity they actually have.
- Magic stock, reservations, task ledgers, network totals, and mixed-terminal entries use `long`. Native Botania, Ars Nouveau, Goety, and RS APIs that still accept `int` are handled by explicit saturated or chunked adapters at the boundary.

### Myriad Realms Guixu Disk

- One disk stores items, fluids, and magic resources in the native RS disk drive. Item and fluid entry limits, per-entry payload size, and total payload size are configurable.
- Each exact item or fluid key stores up to `Long.MAX_VALUE`. RS-native `ItemStack`, `FluidStack`, and `IStorageDisk` operations still use `int` chunks; RSI aggregates the exact disk amount for the mixed terminal and crafting snapshots without double-counting the native cache.
- `MANA`, `SOURCE`, and `SOUL` remain separate resource rows. `MANA` and `SOUL` can feed RSI recursive crafting; `SOURCE` remains on the native Ars transfer path.
- Magic-resource files now store each resource as a `long`. Existing 12-byte `int` records are detected and read without migration loss.
- Item and fluid amount pages now store `long` values and still read legacy 4-byte amount pages.
- Mixed-terminal item, fluid, and magic quantities, recipe-tree labels, ink counts, and resonant-container HUDs share compact `K/M/G/T/P/E` suffixes so values through `Long.MAX_VALUE` remain inside their cells; exact values remain available in the tooltip.
- NBT-sensitive variants retain identity. The disk participates in storage caches, automation devices, the mixed terminal, JEI/EMI lookup, and recursive item/fluid extraction.
- Existing disks expand automatically when entry limits are raised. Save verification, crash-safe dirty handling, drop protection, void recovery, and UUID-based administrator recovery reduce data-loss risk.
- Missing items or fluids from uninstalled mods are quarantined without blocking normal stock; their original data remains preserved and counts toward capacity.
- Unlimited-capacity RS disks can be converted when the matching recipe is available.
- RS and Beyond Dimensions remain separate inventories. Their balances are never added together automatically.

### Resonance Storage Disk

- RS resonance disks satisfy attributes, inventory ticks, event-driven passives, and item/resource lookups as if carried by the player; supported mutations are written back instead of ticking disposable copies.
- The passive engine combines attribute scanning, configurable tick simulation, and event hooks for items such as potion charms, Pyromancer Staff, Artificial Flower, Spectral Eye Amulet, Nine Sword Books, Terra curios, and infinite potions.
- TaCZ loose ammunition participates in reloads with NBT and its real round count; the gun HUD includes matching disk ammunition, and Shift transfers debit only after a successful disk write.
- Stored powder snow, source, venom, hot-spring fluid, and similar resources participate in recursive crafting; Malum Void Favor and its transmutations can be unlocked through the well interaction.
- The disk opens a 36-slot Resonance Backpack view and cannot be dismantled by the RS `Shift` + right-click shortcut. Only one RS resonance disk is active per network.
- The BD Resonance Network Generator provides the corresponding disk-like passive storage. Right-click to bind a BD network, keep it in the inventory, and let generators on the same network merge when space allows.
- BD resonance access follows network permissions and stores its own Void Favor state. The generator remains a separate BD space and never enters BD `UnifiedStorage`.

### Other modpack integrations

- **Food ordering terminal:** browse and search the food catalog, recursively supply missing ingredients, and place orders in bulk.
- **Mixed terminal:** shows items and fluids in one searchable list, supports filters, JEI transfer, and container filling/draining, with safe rollback when a container cannot accept the result.
- **Fluid-container recipes:** a dedicated category shows filling, draining, and remainder recipes, checks output storage before execution, and supports bookmarking and recipe transfer.
- **RS terminal modes:** switches between crafting, stonecutter, smithing, and anvil workstations; JEI transfer follows the selected mode and falls back to the native 3x3 grid when needed.
- **Recipe actions:** supported recipes receive RSI craft buttons, while linked machines may also receive a button that opens them directly.
- **JEI recipe views:** dedicated pages cover FTB Quests item submission, the Distant Worlds Lithum Altar, and Project MMO salvage.
- **JEI shortcuts:** bookmark missing ingredients, filter by mod, send recipes to an RS grid with `Ctrl+T`, or pull a stack from storage with the middle mouse button.
- **Side panel:** press `Y` to open or close it (disabled by default) and search storage or reach linked machines without leaving the current screen; use `U`/`R` for uses or recipes.
- **Stock overlays:** show stored counts and missing craft amounts; marquee selection can bookmark or hide multiple entries at once.
- **RS search:** supports name, mod (`@`), tag (`$`), tooltip (`#`), and pinyin across item/fluid caches, with background indexing, history, favourites, deletion, and configurable persistent caching.
- **Terminal shortcuts:** press `F` in an RS/BD terminal to fill the search box with the selected JEI/EMI item; hold `Ctrl` and drag across RS slots to take one item from each.
- **Tetra material filtering:** the workbench shows fitting materials, `Ctrl`-hover previews the result, and the list can be sorted by useful stats.
- **Configuration editor:** the JEI config button opens an in-game editor for client, common, server, and storage settings, including search, validation, reset, restart warnings, and saving.
- **Machine automation:** adapters use native recipe and transfer paths where possible and load only with their target mod. Embers solves and remembers Alchemy Tablet codes and runs its Furnace, Mixer Centrifuge, Stamper, and Mini Boiler; Aetherworks automates hammering, refilling, temperature control, and Metal Former item/fluid input.
- **Fluid supply:** water-consuming machines can refill from the selected RS network; `autoCrafting.freeWaterMachines` controls which machines refill without consuming network fluid.
- **Ritual and machine modules:** Goety prepares rituals without activating them; Better Summoning Rituals prepares altars without starting them or collecting world drops; Biomancy supplies Digester, Bio-Lab, Decomposer, and Bio-Forge recipes; Cthulhu Creatures drives counted Flesh Altar batches with multi-altar support.
- **Distant Worlds:** configurable research bypass, Firon failure removal, nearby furnace fuel refill, search radius, per-refill limit, and fuel priority.
- **Cooking automation:** Farmer's Delight, Farmer's Respite, Youkai's Homecoming, Dungeon's Delight, Twilight Delight, BOSSes' Delight, Casualness Delight, Farm & Charm, Candlelight, Bakery, Miner's Delight, Crock Pot, and Gensokyo Delight preserve their native heat, container, batch, fluid, and world-drop rules.
- **HUDs and prompts:** Aetherworks shows hammering, temperature, ember, refill, and automation state; Distant Worlds shows altar, energy, recipe, and pedestal state and can be disabled with `distantWorlds.enableHud`; craft progress and binding hints remain visible in-world.
- **Auto Eat:** SolCarrot diversity, Diet balance, and stack feast support food/effect blacklists, remainder return, activation requirements, execution cost, and per-use limits.
- **Villager trading:** Select an offer and click **Auto trade** to repeat it using your inventory first, then network storage. The button shows trades remaining. Click it again to stop. Trading also stops when supplies or stock run out, or the full batch won't fit. Press `Space` to refill once.
- **Replenishment:** Press `Space` to restock lapis or Apotheosis / Ancient Reforging sigils. At an anvil, click a saved material on the right to restock, or right-click to lock or unlock it.
- **Alex's Mobs Transmutation Table:** hold `Space` to repeatedly perform native transmutations using the first option and normal experience costs. Stops when any of the three options matches a JEI/EMI favourite by item and NBT, or transmutation becomes unavailable. Release and press again to restart; manual buttons remain unchanged.
- **Apotheosis:** the Enchantment Library scans and merges RS stock with server-side validation and safe returns; spawners support upgrade selection, material planning, recursive supply, and RS/BD access.
- **Container transfer:** `F` moves container contents to the current RS/BD network or to a Sophisticated Backpack selected with `G`, respecting filters, blacklists, capacity, text fields, and vanilla `F` contexts.
- **Sophisticated Backpacks:** magnet, pickup, feeding, refill, deposit, and void upgrades can use RS; the dimensional magnet supports world fluid collection, JEI fluid filtering, ghost-slot controls, and container/upgrade safety checks.
- **FTB Quests:** crafted/stored item progress, storage-backed submission, missing-task scans, bulk claim-all, and optional sidebar buttons; existing authoritative task handlers take priority.
- **Custom GUIs:** Crabber's Delight, Metal Barrels, PGP, EMX Arms, Apotheosis, Ancient Reforging, enchanting tables, Enchanting Infuser variants, and Tetra workbenches can be bound and opened remotely.
- **Small tools:** JEI favourites protect trades, Construction Wands count stored blocks, RSI Void Upgrades discard matching incoming items, and Miner's Delight, Terra Curio, History Stages, and native EMI placement remain integrated.

## Quick Start

1. Install RSI and JEI. Connect RS or BD if desired; ordinary crafting-table recipes can also be crafted recursively from the player inventory alone.
2. For machine processing, hold a compatible network linker or terminal and bind a supported machine with `Alt` + right-click, or press `;` nearby to scan.
3. Open a recipe in JEI/EMI and use the RSI craft action. When the recipe needs a specific output or base item, such as for an armor trim, choose the target before previewing. Search by name, item ID, or pinyin. If there is only one choice, the preview opens directly.
4. Review the tree, missing materials, and machine conditions; choose material sources, recipes, quantity, and output destination, then confirm.
5. Press `P` for crafting progress and bound machines. Cancel in the screen or with `/rsi cancel`.

## Controls

All keys can be changed in Minecraft Controls.

| Key | Action |
|---|---|
| `F` | Transfer container contents, or fill RS/BD search from the selected JEI/EMI item |
| `G` | Switch transfer target between RS and Sophisticated Backpack |
| `Y` | Toggle the RS side panel |
| `P` | Toggle the RSI control center, including active crafts and bound-machine management |
| `;` | Bind nearby supported machines |
| `Alt` + right-click | Bind the held terminal to the targeted machine |
| `Alt` + left-click | Filter JEI ingredients by mod |
| `Alt` + middle-click | Clear the JEI ingredient search |
| `Ctrl+T` | Send a JEI recipe to the RS crafting grid |
| `Space` + left click | Click an RS grid item to fill matching stacks and empty slots. Click any slot in the main inventory or hotbar to deposit all accepted items in that section, regardless of type. Rebind under **RS Grid Bulk Transfer** |
| `Ctrl` + left-drag | Take one item from each RS slot |
| Left-drag, then `A` / `H` / `Esc` | Bookmark / hide / clear a JEI marquee selection |
| `U` / `R` | Show uses / recipes for the hovered side-panel item |
| `Space` | Refill villager payments, lapis, or reforging sigils |

## Compatibility

Integrations are optional and discovered at runtime. JEI/EMI use the target mod's native categories and, where supported, native workstation entries.

<details>
<summary><strong>Full compatibility table</strong></summary>

| Mod | Supported recipes or machines |
|---|---|
| JEI / EMI | Recipe-browser craft and machine buttons, recipe transfer, missing-material bookmarks, Tetra material tools, storage pull, and dedicated FTB/Distant Worlds/PMMO categories |
| The Long Travail | Spring Crown JEI variants use the selected flower's NBT as the recursive target |
| Vanilla / Brick Furnace | Furnace, blast furnace, smoker, campfire, brewing stand, stonecutter, smithing, anvil, enchanting |
| Iron Furnaces | Furnace tiers in furnace, blasting, and smoking modes, including factory/rainbow stack batches and multi-machine balancing |
| Sophisticated Storage | Chest upgrades |
| Botania | Mana Pool/catalysts, Petal Apothecary, Runic Altar with automatic wand activation, Botanical Brewery, Alfheim trade, Terra Plate, Pure Daisy |
| Improved Botania Pools | Alfheim, Asgard, Muspelheim, and Nilfheim Mana Pools, using Botania infusion recipes, catalysts, batching, and load balancing |
| MythicBotany | Mana Infuser recipes, including custom recipes supported by the modpack |
| Ars Nouveau | Imbuement Chamber, Enchanting Apparatus, and recursive Scribes' Table glyph crafting; either physical table half can be bound |
| Iron's Spells 'n Spellbooks | Scroll Forge and Arcane Anvil scroll creation/upgrades, including Refined Mod, T.O Magic 'n Extras, Peyro's Scythe, GTBC's Geomancy Plus, and other compatible addon scrolls |
| Apprentice Codex | Essence Smoker and Spellcaster Workbench |
| ISS CSW | Spell Forge and multi-scroll spell-mixing recipes |
| Goety / Goety Awaken | Infusers, brazier, altar, cage, candlestick, supported rituals, and the Witch Cauldron catalog with recursive supply and automatic stirring |
| Better Summoning Rituals | Remote altar preparation, counted materials, catalysts, rollback, and conflict recovery; final activation and world-drop collection stay manual |
| Biomancy | Digester, Bio-Lab, Decomposer, and Bio-Forge with nutrient/fuel handling, item/fluid input, batching, and native machine rules |
| Cthulhu Creatures | Flesh Altar recipes with counted materials, batch insertion, multi-altar execution, remote GUI, and recursive planning |
| Malum | Spirit Altar, Spirit Crucible, Runic Workbench, Spirit Infusion and related recipes; adjacent altars collect outputs independently and nearby Catalyzers/Runewood Obelisks retain their acceleration effects |
| Eidolon | Worktable, Crucible, and Brazier |
| Forbidden & Arcanus | Hephaestus Forge, Clibano, smithing/apply-modifier flow |
| Wizards Reborn | Crystallizer, Arcane Iterator, Workbench, and Crystal Ritual |
| Touhou Little Maid | Maid Altar, including automatic P-point replenishment from RS |
| Touhou Little Maid - Personality | Resonance Disks support potato charge recovery, Ripple Bow memories, automatic battle device storage and detection of stored vow maids. Echoes of Days Past reads discs from the disk while equipped. |
| Wishing Fountain | Built fountain binding and biome/structure map wishes; weather wishes without item outputs remain manual |
| Embers Rekindled | Alchemy Tablet, Melter, Mixer Centrifuge, Stamper, and Mini Boiler; the Alchemy Tablet supports automatic trial-and-error code inference, saved inference results, and deterministic layouts |
| Create (6.0.8) | Millstone, Crushing Wheels (with Milling fallback), Mechanical Press (Depot pressing and Basin compacting), Mechanical Saw (`cutting` and `stonecutting`), Mechanical Mixer (Mixing, automatic shapeless, and automatic potion brewing), Spout, Item Drain, Deployer, Manual Item Application, Sandpaper Polishing, Mechanical Crafter (including >3×3 and `automatic_shaped`), Sequenced Assembly, Toolbox Dyeing, and Item Copying. Encased Fan processing (`fan_washing`, `fan_smoking`, `fan_blasting`, `fan_haunting`) and display-only entries are intentionally excluded |
| Aetherworks | Aetherium Anvil, Forge Tool Station, and Metal Former, including automatic hammering, material refilling, forge-lever temperature control, and temperature/ember/hit-progress HUDs. Metal forming supports recursive item and RS fluid inputs; attach it to a complete forge, supply ember, and empty its item slot and fluid tank first |
| The Aether | Freezer, Incubator, and Altar |
| Crock Pot | Crock Pot, Portable Crock Pot, and Birdcage parrot feeding/egg recipes |
| Farmer's Delight | Cooking Pot, Skillet, Cutting Board, and compatible Arcane Stove recipes |
| Dungeon's Delight | Monster Pot recipes with serving-container planning, input buffering, and concurrent pots using native monster heat sources |
| Farmer's Respite | Kettle |
| Youkai's Homecoming | Moka Pot, Fermentation Tank, single- or multi-layer Steamer, Kettle, cooking pots, Cuisine Board |
| Twilight Delight | Fiery Cooking Pot with its native self-heating behavior and Farmer's Delight cooking recipes |
| BOSSes' Delight | Soul Cooking Pot with cold-source validation, container handling, and batch cooking |
| Casualness Delight | Deep Frying Pan with native heat validation and captured world-drop results |
| Farm & Charm | Cooking Pot and Roaster with native heat, container, and batch rules |
| Candlelight | Large Cooking Pot / copper cooking pot using Farm & Charm cooking recipes and Candlelight stoves |
| Bakery | Small Cooking Pot using the shared Farm & Charm cooking recipe and heat rules |
| Gensokyo Delight | Fermentation Tank, Steamer, Kettle, cooking pots, and Cuisine Board across renamed field layouts |
| Immortaler's Delight | Old and new Enchantal Cooler variants and Hot Spring infusion recipes; Hot Spring Bucket resources can participate through Resonance Disks |
| Apotheosis | Fletching, Gem Cutting, Enchantment Library, Reforging, and Spawner upgrades |
| TACZ and compatible gun packs | Gun Smith Table |
| Avaritia | Compressed through Extreme crafting tables, Extreme Smithing, Neutron Collector, Compressed Chest, and related machines |
| Until Eternity | Recursive 5×5 End Crafting Table recipes; “I'm Full!” in a Resonance Disk activates the mod's food and thirst protection, and Vibrant Amethyst grants Amethyst Blessing through the mod's native handler |
| SlashBlade | Crafting recipes with NBT-sensitive blade conditions |
| Confluence | Workshop |
| Distant Worlds | Lithum Altar and related interactions; crosshair HUD for recipe, energy, recovery, and all eight pedestal states |
| Lychee | Virtual item-inside/soaking and block-interaction recipes; block interactions can run through a bound Mechanical Press |
| Farming for Blockheads | Market exchanges that can also be used as crafting steps |
| Project MMO | Salvage recipes |
| Crabber's Delight | Crab Trap processing |
| Tetra | Remote workbench GUI, material filtering, Ctrl-hover result preview, and configurable JEI material sorting |
| Miner's Delight | Copper Pot recipes with container-aware batching |
| Terra Curio | Workshop recipes, binding and container-transfer protection |
| FTB Teams / FTB Quests | Storage-backed submission, item-task progress, bulk claiming, and optional sidebar actions |
| Beyond Dimensions | An alternative storage network for supported crafting, machine access, and JEI extraction |
| Curios | Linker discovery in accessory slots, resonance/passive integrations, and FTB reward-item detection |
| FTB Chunks / Cadmus | Claim-aware machine binding and remote operation checks |
| Sophisticated Backpacks | Remote GUI/transfer, RS-connected magnet/pickup/feeding/refill/deposit/void upgrades, world-fluid collection, and Majrusz compacting |
| Enchanting Infuser | Remote GUI binding for the normal and advanced enchanting infusers |
| History Stages | Recipe availability respects stage locks during planning |
| Construction Wand | Blocks in connected storage count toward wand building |
| Easy Villagers / Trade Cycling / Trade Refresh / Retraining | Favourite JEI items can prevent a villager trade from being rerolled |

</details>

Mini Boiler boiling recipes use RS fluids and batch by input tank, gas tank, and remaining operations. Keep the connected machine supplying waste heat, bind the boiler itself, and disable output extraction pipes during crafting. Built-in conversions are 1 mB water to 5 mB steam and 1 mB dwarven oil to 1 mB dwarven gas.

### Create (6.0.8) setup & compatibility notes

Enable or disable Create integration via `integrations.enableCreate` (default `true`) in `config/rs_integration/common.toml`. All supported Create recipes run through real bound Create machines (or native player-hand interaction for manual item application and sandpaper polishing) with exact chance/weighted-pool accounting and no double-rolling:

- **Scope & fan exclusion:** All 18 non-fan Create JEI categories are supported (`milling`, `crushing`, `pressing`, `sawing`, `block_cutting`, `mixing`, `automatic_shapeless`, `automatic_brewing`, `packing`, `automatic_packing`, `spout_filling`, `draining`, `deploying`, `item_application`, `sandpaper_polishing`, `automatic_shaped`, `mechanical_crafting`, `sequenced_assembly`), plus `toolbox_dyeing` and `item_copying`. **Encased Fan processing** (`fan_washing`, `fan_smoking`, `fan_blasting`, `fan_haunting` / `create:splashing`, `create:haunting`) is intentionally **excluded** and will not hijack vanilla Furnace/Smoker/Blast Furnace bindings; vanilla smelting/smoking/blasting and crafting the Encased Fan block itself remain unaffected. Pure display entries (`create:conversion`, `create:mystery_conversion`, and JEI fake log-stripping entries) are likewise excluded.
- **Kinetic power & speed:** Every kinetic machine requires rotation without overstress. Only the **Mechanical Mixer** requires at least `SpeedLevel.MEDIUM` (default `>= 30 RPM`); all other kinetic machines accept any non-zero RPM. Stall timers pause automatically if kinetic power or heat is interrupted mid-craft.
- **Millstone & Crushing Wheels:** Keep Millstone output slots clear (a full output slot pauses milling). For Crushing Wheels, bind either wheel or the center controller block—RSI normalizes the binding to the paired controller, verifies opposite rotation, respects `crushing -> milling` priority, and blocks inputs with no matching recipe so items are never destroyed.
- **Mechanical Press (Depot vs. Basin):** RSI distinguishes the two modes automatically from the block 2 blocks directly below the Press: a **Depot** binds as single-item pressing (`create_press`), while a **Basin** binds as compacting (`create_compacting`). Open, stopped, tilted, or occupied Mechanical Belts are rejected before consuming materials—use a dedicated Depot 2 blocks below without overhead Funnels.
- **Basin & Blaze Burner rules (Mixer / Compacting):** Keep the Basin facing down (`FACING=DOWN`, no active side output spout) so outputs remain inside the Basin for RS/BD collection; clear leftover items/fluids first (capacity: up to 9 item stacks and 2 fluid types up to 1000 mB each). Set the Basin filter slot whenever multiple recipes share identical inputs. `HEATED` recipes require an active Blaze Burner (`>= FADING`; passive `SMOULDERING` heat/campfires/lava do not qualify), and `SUPERHEATED` requires `SEETHING`.
- **Mechanical Saw (`sawing` & `block_cutting`):** Place the Saw facing **upward** (`FACING=UP`). When multiple cutting/stonecutting recipes share the same input, place the desired output in the Saw's filter slot—otherwise RSI blocks execution before taking materials so the Saw cannot cycle to the wrong output.
- **Spout & Item Drain:** Place a Depot 2 blocks below the Spout (no open Belts or overhead Funnels). Spout tank capacity is `1000 mB`; Item Drain tank capacity is `1500 mB` (up to `1000 mB` per generic `IFluidHandlerItem` drain) with horizontal item access and non-top fluid access. Regular water bottles map to `250 mB minecraft:water`, while other potions preserve `Potion`/`Bottle`/`CustomPotionEffects` NBT via `create:potion`. Ensure your selected RS or Beyond Dimensions network provides fluid storage for fluid inputs/outputs (RS and BD balances are never merged).
- **Deployer, Manual Application & Sandpaper:** Bind a downward-facing Deployer with a Depot 2 blocks below, set to **Use** mode (not Punch), unpowered by redstone, with an empty overflow buffer and a compatible filter. `keepHeldItem` catalysts are reused in-hand and any previous hand item is restored afterward. Consumables and tools that wear require an empty hand. If all matching hands are occupied, clear one and recalculate to enable ordering. Automatable `item_application` recipes prefer a bound Deployer + Depot and fall back to real manual execution when none is bound (`_manual_only` runs manually). Sandpaper polishing consumes 1 durability per item and prioritizes sandpaper stored in the Resonance Disk.
- **Mechanical Crafter (`mechanical_crafting` & `automatic_shaped`):** Click any crafter in a same-facing, cycle-free array converging to one terminal crafter; RSI normalizes the binding to the terminal. Supports >3×3 grids up to 9×9 (e.g., 5×5 Crushing Wheels), slot covers, and `acceptMirrored`. At the terminal exit, use an **empty Depot** or a **dedicated empty output container** (occupied containers are rejected before taking materials). Recipes that return buckets or bottles require a closed output. Keep other suppliers off this exit. Cancellation returns collected items only. Check the exit for any remaining items.
- **Sequenced Assembly** uses one bound machine per operation type. RSI transfers parts between stations. Place an empty Depot under each Deployer, Press and Spout. Start with an empty Deployer and allow every held ingredient through its filter. An upward Saw must accept intermediate cutting results. Server tests covered Sturdy Sheets, Train Tracks and Precision Mechanisms. The last recipe reuses one Deployer for five rounds of three steps and returns the actual result, including scrap. Cancelling returns unused materials and preserves progress on recovered parts.

Custom GUI defaults include Crabber's Delight, Metal Barrels, PGP, EMX Arms, Apotheosis, and Ancient Reforging, so they can be bound and opened remotely even without recipe automation.

## Developer API

Third-party recipe, machine, execution, resonance inventory, and Consumer integrations are documented
in [docs/api/README.md](../api/README.md). The single project [LICENSE](../../LICENSE)
contains the proprietary terms for RSI and the limited interoperability terms
for the public API.

The magic-resource entry points below are specific to RS and BD; their balances
are not shared or merged. Their scope differs from the three public APIs above.
See [additional entry points and boundaries](../api/README.md#17-补充入口与边界)
in the guide before using these entry points.

RS magic resources are available through [`RsiMagicApi`](../../src/main/java/com/huanghuang/rsintegration/api/magic/RsiMagicApi.java):

```java
RsiMagicApi.Session session = RsiMagicApi.network(network);
long available = session.available(MagicResourceKind.SOUL);

try (MagicResourceNetworkPool pool =
             session.reserve(MagicResourceKind.SOUL, available)) {
    long extracted = pool.withdraw(available);
    // Use the extracted souls.
}
```

BD magic resources are available through [`BdMagicApi`](../../src/main/java/com/huanghuang/rsintegration/api/magic/BdMagicApi.java):

```java
BdMagicApi.Session session = BdMagicApi.network(player, networkId);
long souls = session.amount(BdMagicApi.SOUL_KEY);
```

- `RsiMagicApi.Session` provides `amount`, `available`, `insert`, `extract`, and `reserve` with `long` quantities.
- `BdMagicApi` provides `MANA_KEY`, `SOURCE_KEY`, `SOUL_KEY`, and matching `Session` methods.
- `BdMagicApi.registerAlias(alias, canonical)` rewrites registered alias keys in BD insert/extract handlers.
- An alias key must already be registered in BD's `StackKeyRegistry`; RSI does not create third-party key types.

Recipe handlers describe instant execution through `InstantRecipePolicy`: `NONE` preserves one-at-a-time execution, `LEDGER_TRANSACTION` permits direct deterministic settlement, and `SIMULATED_ASSEMBLY` enables a bounded real-assembly batch. Reusable inputs must remain `CATALYST` material roles rather than being copied into a separate multiplication path.

## Configuration

- `config/rs_integration/common.toml`: feature switches and optional integrations.
- `config/rs_integration/storage.toml`: mixed terminal, unified-disk limits, disk-manipulator batching, storage save verification, transfer packet limits, and fluid-container checks.
- `saves/<world>/serverconfig/rs_integration/server.toml`: server crafting, machine, and magic-resource behavior.
- `config/rs_integration/client.toml`: UI, JEI, and Tetra display options.

The former `[integrations]` settings `enableYoukaisHomecomingCookingPotInputBuffer` and `youkaisHomecomingCookingPotInputBufferLimit` have been retired. Forge configuration correction removes them on upgrade. Cooking pots continue to reserve materials for one operation at a time; steamer preloading settings are unchanged.

With the `CUSTOM` theme selected, the client `[craftingUi]` colors apply to the plan list, plan material cells, crafting monitor, and shared controls. `panel`, `canvas`, and `text` control backgrounds and text; `materialStored`, `materialRunning`, `materialScheduled`, `materialBlocked`, `materialStopping`, and `materialCompleted` control material status backgrounds. Use quoted `#RRGGBB` or `#AARRGGBB` strings, such as `panel = "#D0CFD6"`; `AA` is opacity (`FF` opaque, `00` transparent). Changes apply after configuration reload or after applying them in the in-game client config editor. See the [default custom color values](../config/crafting-ui.example.toml).

Click the palette icon in the crafting workspace or control center to open the theme wheel. Up to eight cards appear per page; ‹ / › changes pages. Click a card to apply it, or use the arrow keys or scroll wheel and press Enter. Escape, right-click, or clicking outside cancels. All pages share `[craftingUi].theme`, which defaults to `QUARTZ`. On upgrade, the old monitor theme takes precedence; the old tree theme is used if the monitor setting is absent or invalid. Retired names migrate to the closest preset. Presets preserve custom colors; switch back to `CUSTOM` to restore them. See [theme configuration](../config/plan-ui.md).

In the theme wheel, choose **Custom Background / Insert Image…** to create or select a background template. The recursive crafting workspace can use its own background; the control center's plan list, running tasks, and bound machines share a separate setting. See [custom backgrounds](../config/plan-ui.md#自定义背景).

The client `[tooltips]` section provides `customBackgrounds` for RSI's themed item backgrounds, plus `obscureTooltipsCompat` and `modernUiCompat` to keep Obscure Tooltips and Modern UI's rounded tooltips from replacing them. All three default to `true`, take effect after configuration reload, and are available in the in-game client config editor. Disabling the background master switch also disables both compatibility overrides; other items and font settings are unchanged.

Planning limits, preferred recipes/material variants, probability-attempt caps, input-buffer limits, graph/operation concurrency, creative magic-container deposit size, and parallel delegate policies are configurable. The server-side `magicResources.pinnedBackend` only breaks ties when no active scope claims the route and never merges RS with BD.

`integrations.enableGoetyCauldron` defaults to `true` and enables opening the Witch Cauldron with a terminal, refilling water, and brewing in one action. It also requires `integrations.enableGoety`. The cauldron uses the player's current default storage without a separate binding, recursively crafts missing materials, adds them in native order, and stirs with a ladle. Soul supply is shared with the Necro Brazier. Plain water is allowed when opening; existing brews, waste, ingredients, or active operations must be handled first. Restart the game after changing this switch.

`integrations.enableGoetySoulReverseRefill` is disabled by default. When enabled, soul consumption from an Arca refills it to capacity from the bound RS network. Attempts are limited to once per player every 20 ticks.

`integrations.goetyBrazierVirtualCandleCount` defaults to `64` with a maximum of `1024`, shared by recursive Necro Brazier crafting and Witch Cauldron automation. Without physical Soul Candlesticks, in-memory candles advance the operation and consume souls for actual progress, preserving the recipe's total cost. Manual ignition keeps Goety's original structure requirements.

The Witch Cauldron catalog supports localized names, full pinyin, pinyin initials, multiple search terms and ordered fuzzy matching. Automated stirring calls the native brewing function without replacing the held item; the ladle may remain in the inventory, offhand or current storage network. With RSI and Jade installed on both sides, Jade shows the current output, brew effects, brewing state, soul progress, water level and heat status.

`autoCrafting.freeWaterMachines` controls free water refills and includes `goety_witch_cauldron` by default. Omitted machines consume fluid from the selected storage network; the cauldron also accepts water buckets or bottles from its slot or the player's inventory. `[]` disables all free refills, and the config comments list the default machine IDs.

Settings retain existing values during upgrades when possible. New list entries may need to be added manually.

`storage.diskManipulator.enabled` is enabled by default. All disk manipulators share the per-tick `budgetMicros` time slice and split work using `maxOperationsPerTick` and `maxItemsPerOperation`; disabling it restores the original RS behavior. `noProgressCooldownTicks` prevents repeated scans when the network or disk cannot accept more items.

Grid search caches live under the game directory at `rs_integration/cache/grid_search` and are never written into the config files. Legacy files under `config/rs_integration/grid_search_cache` migrate automatically when read.

## Diagnostics

- `/rsi cancel`: cancel the current craft.
- `/rsi_fluid_refund`: claim refund vouchers retained after an inventory-full or offline event.
- `/rsi_item_refund`: claim ordinary crafting refunds retained while the player was offline.
- `/rsi_debug`: operator diagnostics for chains, bindings, handlers, reservations, and performance (permission level 2).
- `/rsi_unified_disk list [page]` and `recover <uuid>`: list checkpoints and recover a lost unified-disk credential (permission level 2).
- `/rsi_storage_test insert <amount> <item>` inserts a finite `long` amount into the player's resolved RS network in native `int` chunks (permission level 2).
- `/rsi_storage_test snapshot|simulate_insert|roundtrip <amount>`: explicit RS storage smoke tests for operators.
- `diagnosticVerboseLogging`: enable detailed resolver and dispatcher logs.
