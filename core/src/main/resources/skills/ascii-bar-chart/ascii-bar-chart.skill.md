---
name: ascii-bar-chart
description: "Draw a vertical ASCII bar chart of liquidity distribution from price buckets with liquidity values. Use it when asked for an ASCII, text or terminal bar chart of liquidity, a liquidity histogram or a distribution by price."
usage: "<price: liquidity, one bucket per line>"
version: 1
type: skill
created: 2026-10-29
updated: 2026-10-29
generator: claude-code
tags: [skill, ascii, chart, liquidity]
inputs: [buckets]
---

# ASCII Bar Chart (liquidity distribution)

**What it does:** turns a list of price buckets with liquidity values into a vertical bar chart made of text.

## Rules

1. Output ONLY the chart inside one code block. No explanations, no narration.
2. Never invent numbers. Use only the buckets the user gave.
3. If there are no buckets, call `ask_user` and ask for them in the format `price: liquidity`, one per line.

## Input format

One bucket per line, `price: liquidity`:

```
1.00: 20
1.10: 45
1.20: 80
1.30: 100
1.40: 60
1.50: 25
```

## Steps

1. Find the max liquidity value.
2. Bar height = liquidity / max * 10, rounded half up (4.5 becomes 5). Chart height is 10 rows. A value above 0 gets at least 1. For the example: 20→2, 45→5, 80→8, 100→10, 60→6, 25→3.
3. Draw each bar with `███` (3 characters). Put 1 space between bars.
4. Draw 10 rows from the top (row 10) to the bottom (row 1). In row N a bar shows `███` if its height is at least N, otherwise 3 spaces.
5. Put the max value on the left of the top row and keep every row aligned with `   |`.
6. Under the bars draw the axis line: `  0+` then `---` for each bar, separated by `-`.
7. Under the axis write each price label cut to 3 characters, separated by 1 space, aligned under its bar.
8. The first line is the title `Liquidity Distribution`.
9. Check: every row has the same length, the tallest bar reaches the top row, bars are in the same order as the input.

## Expected output for the example

```
Liquidity Distribution
100|            ███
   |            ███
   |        ███ ███
   |        ███ ███
   |        ███ ███ ███
   |    ███ ███ ███ ███
   |    ███ ███ ███ ███
   |    ███ ███ ███ ███ ███
   |███ ███ ███ ███ ███ ███
   |███ ███ ███ ███ ███ ███
  0+-----------------------
    1.0 1.1 1.2 1.3 1.4 1.5
```

Now draw the chart for the user's data.
