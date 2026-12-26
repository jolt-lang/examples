# Counter

A page that works on its own before it sends anything.

<state count={1} />
<let double={count * 2} />

<card title="Counter">
<row>
<button onpress={set(count, count + 1)}>+1</button>
<button onpress={set(count, 1)}>reset</button>
</row>

Count: {count}, double: {double}

{#if count > 2}
Big now.
{:else}
Small still.
{/if}
</card>

<metric label="Count" value={count} />

# Order

<form id="order">
<input type="number" bind="qty" min=1 max=10 value=2 />
<radio-group bind="size" label="Size" value="s">
<radio value="s">Small</radio>
<radio value="l">Large</radio>
</radio-group>
<select bind="flavour" label="Flavour">
<option value="vanilla">Vanilla</option>
<option value="mint">Mint</option>
</select>
<slider bind="heat" min=0 max=10 value=5 label="Heat" />
<switch bind="gift" label="Gift wrap" />
<button submit>Order</button>
</form>
