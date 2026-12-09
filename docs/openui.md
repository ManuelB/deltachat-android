# OpenUI Lang in the chat with the AI agent

In the chat with yourself, a message that contains a program in
[OpenUI Lang 1.0](https://www.openui.com/docs/openui-lang/specification) is rendered instead of
shown as text. The interpreter is `src/main/assets/openui/openui.js`; it is a small implementation
of the language with a library of components of its own. Programs have to use the components
below: unknown components are left out and reported in the log.

## Where a program is found

- The whole text of a message is a program (it has a statement `root = …`).
- Prose followed by the program, or a fenced block of code (` ``` ` or ` ```openui `) within prose.
  The prose is shown as text above the program.
- An attached file whose name ends with `.openui` (at most 256 KiB).
- A stored message with the markers `]]>openui:content`, `]]>openui:context`, `]]>openui:end`.

## Language

Statements `name = expression`, the entry `root`, forward references, `$variables` with a default,
positional arguments, arrays, objects, member access (also over arrays of objects: `rows.amount`),
`a ? b : c`, arithmetic and comparisons.

Functions: `@Count`, `@Sum`, `@Avg`, `@Min`, `@Max`, `@First`, `@Last`, `@Filter`, `@Sort`,
`@Round`, `@Abs`, `@Floor`, `@Ceil`, and for statistics `@Mean`, `@Median`, `@Quantile(list, p)`,
`@Std` and `@Var` (of a sample, n − 1) and `@Corr(xs, ys)` (Pearson).

Actions: `@ToAssistant(message)`, `@OpenUrl(url)`, `@Set($variable, value)`, `@Reset($variable)`,
custom actions `@Name(…)` and lists of them with `Action([…])`. `Query`, `Mutation` and `@Run` are
not supported.

## What actions do in the chat

| The button has | Result |
|---|---|
| `@ToAssistant("text")` | `text` is sent as a message |
| no action, or a custom action | `<button id> clicked` is sent |
| `@Set` / `@Reset` only | the program is drawn again, nothing is sent |
| `@OpenUrl(url)` | the browser opens after a confirmation; `http` and `https` only |

The id of a button is the name of the statement that defines it (`approve = Button("Pay")` →
`approve`), else an action given as plain text (`Button("Info", "info")` → `info`), else its label.

Addresses of the web inside any text, and `[label](https://…)`, are links.

## Components

Arguments are positional, in the order given. Optional arguments are in brackets.

### Layout and text

| Component | Arguments |
|---|---|
| `Stack` | `children, [direction: "column" \| "row"], [gap: "none" \| "s" \| "m" \| "l"]` |
| `Card` | `children, [variant: "plain" \| "highlight" \| "ink" \| "tint"]` |
| `CardHeader` | `title, [subtitle], [tag]` |
| `Header` | `title, [subtitle]` |
| `TextContent` | `text, [variant: "body" \| "muted" \| "small" \| "title" \| "overline"]` |
| `Tag` | `label, [variant]` |
| `Callout` | `variant: "info" \| "warning", title, [text]` |
| `Progress` | `value, max, [label]` |
| `StatCard` | `label, value, [hint]` |
| `KeyValue` | `label, [value]` |
| `List` | `items, [ordered]`: items are texts or components such as `ListItem` |
| `ListItem` | `title, [subtitle], [value]` |
| `Divider` | none |
| `Tabs` | `tabs`: a list of `Tab(label, children)` |
| `Accordion` | `title, [children], [open]` |

### Input and actions

| Component | Arguments |
|---|---|
| `Button` | `label, [action], [variant: "primary" \| "secondary" \| "highlight" \| "ink" \| "text"]` |
| `Buttons` | `buttons, [direction: "row" \| "column"]` |
| `Link` | `label, url` |
| `Input` | `[label], [$variable], [placeholder], [type: "text" \| "number"]` |
| `Select` | `[label], [$variable], options`: options are values or `{value, label}` |
| `Checkbox` | `label, [$variable]` |

### Tables

| Component | Arguments |
|---|---|
| `Table` | `columns`: a list of `Col(label, values)`; a value may be a component such as `Tag`, `Link` or `Button` |
| `DataTable` | `rows, [columns], [title]`: `rows` is a list of objects, `columns` a list of field names or `{field, label}` |
| `PivotTable` | `rows, rowField, [columnField], [valueField], [aggregate: "sum" \| "count" \| "avg" \| "min" \| "max"], [title]` |

A pivot table has one row for every value of `rowField` and one column for every value of
`columnField`, with totals at the right and at the bottom. Without `valueField` it counts.

Amounts (`1.200,00 €`, `12 %`) stand at the right, short codes and dates (`INV-2026-042`,
`14.12.2026`) stay in one line, longer texts wrap. A table that is still wider than the screen
scrolls sideways within its card. `null` in the values of a column leaves the cell empty.

### Charts

| Component | Arguments |
|---|---|
| `BarChart` | `labels, series, [variant: "grouped" \| "stacked" \| "horizontal"], [title], [fit]` |
| `LineChart` | `labels, series, [variant: "line" \| "area"], [title], [fit]` |
| `AreaChart` | `labels, series, [title]` |
| `PieChart` | `labels, values, [variant: "donut" \| "pie"], [title]` |
| `Series` | `name, values, [errors]` |
| `ScatterChart` | `points, [fit], [title], [xLabel], [yLabel]` |
| `Points` | `name, x, y`: a series of a scatter plot, `x` and `y` are lists of numbers |
| `Histogram` | `values, [bins], [fit: "normal" \| "lognormal" \| "kde"], [title], [xLabel]` |
| `BoxPlot` | `labels, samples, [title], [yLabel]` |
| `Sankey` | `links, [title], [unit]` |
| `Flow` | `source, target, value`: a flow of a Sankey diagram |

`series` is a list of `Series`, or a plain list of numbers for a single series. A chart shows at
most six series or slices; further ones are summed up. Tapping a mark names its label, series and
value below the chart.

### Scientific charts

The charts are drawn by the interpreter itself; no library is loaded.

**Standard deviation and other errors.** `Series(name, values, errors)` draws an error bar of
± the error at every value, in grouped bar charts and in line charts. A value that is itself a
list of numbers is a sample: the chart shows its mean, with the standard deviation of the sample
as the error bar.

```
BarChart(["Control", "Dose 1"], [Series("Before", [5.1, 5.2], [0.3, 0.4]), Series("After", [[4.8, 5.1, 5.3], [5.8, 6.1, 6.3]])])
```

**Scatter plot.** `points` is a `Points`, a list of them (one color each, at most six), or a plain
list of pairs `[x, y]` or of objects `{x, y}`.

**Fitted models.** `fit` of `ScatterChart`, `LineChart` and `BarChart` is one of `"linear"`,
`"quadratic"`, `"cubic"`, `"exponential"`, `"logarithmic"`, `"power"` (least squares; the last
three are fitted to the logarithms and need positive values). Every series gets its model as a
dashed line, and the equation with R² below the chart. In charts over labels, x counts the labels
from 1. A model that cannot be fitted, e.g. an exponential one to negative values, is left out.

**Histogram.** `values` are the raw numbers. `bins` is the number of bins, a list of the edges of
the bins, or left out: the width then follows the rule of Freedman and Diaconis, rounded to a step
that reads well. `fit` lays a distribution over the bars, scaled to their counts: `"normal"`
(mean and standard deviation of the sample are named below), `"lognormal"`, or `"kde"`, an
estimate of the density with a Gaussian kernel and the bandwidth after Silverman.

**Box plot.** One box for every label. `samples` is a list with one entry for every label: a list
of raw numbers, or the five numbers `{min, q1, median, q3, max}` with optional `mean` and
`outliers`. From raw numbers the box shows the quartiles and the median as a line, the mean as a
dot, whiskers to the last value within 1.5 times the interquartile range, and what lies beyond as
outliers.

**Sankey diagram.** `links` is a list of `Flow(source, target, value)`, of lists
`[source, target, value]` or of objects `{source, target, value}`. The nodes are placed in columns
from left to right; a node where everything ends stands in the last column. The sources at the
left have a color each, and so have the flows that leave them. `unit` is written after the values.
A flow that closes a circle is left out.

## Example

```
root = Stack([chart, pivot, buttons])
months = ["Jan", "Feb", "Mar"]
chart = BarChart(months, [Series("Income", [4200, 4200, 4350]), Series("Spending", [3100, 2850, 3900])], "grouped", "Income and spending")
rows = [{kind: "Rent", quarter: "Q1", amount: 3600}, {kind: "Food", quarter: "Q1", amount: 1330}, {kind: "Rent", quarter: "Q2", amount: 3600}]
pivot = PivotTable(rows, "kind", "quarter", "amount", "sum", "Spending per quarter")
buttons = Buttons([details, Button("Thanks", @ToAssistant("Thanks, that is all"), "secondary")])
details = Button("Show details")
```

Tapping "Show details" sends `details clicked` to the agent. Longer examples are
[examples/household.openui](examples/household.openui) and, for the scientific charts,
[examples/measurements.openui](examples/measurements.openui).
