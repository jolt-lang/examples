# Widgets

Status <badge color=green>online</badge> now, and a [coloured]{.blue} word.

<state count={1} step={2} />
<let total={count * step} />

<card title="Order">
<row>
<button onpress={set(count, count + 1)}>+1</button>
<button onpress={set(count, 1)}>reset</button>
</row>
Total: {total}
</card>

{#if count > 3}
<metric label="Big" value={count} />
{:else}
<metric label="Small" value={count} />
{/if}

<form id="order">
<input type="number" bind="qty" label="Quantity" min=1 max=10 />
<radio-group bind="size">
<radio value="s">Small</radio>
<radio value="l">Large</radio>
</radio-group>
<select bind="flavour">
<option value="vanilla">Vanilla</option>
<option value="mint">Mint</option>
</select>
<slider bind="heat" min=0 max=10 label="Heat" />
<switch bind="gift" label="Gift wrap" />
<button submit>Order</button>
</form>
