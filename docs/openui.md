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
`@Round`, `@Abs`, `@Floor`, `@Ceil`.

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
| `Table` | `columns`: a list of `Col(label, values)` |
| `DataTable` | `rows, [columns], [title]`: `rows` is a list of objects, `columns` a list of field names or `{field, label}` |
| `PivotTable` | `rows, rowField, [columnField], [valueField], [aggregate: "sum" \| "count" \| "avg" \| "min" \| "max"], [title]` |

A pivot table has one row for every value of `rowField` and one column for every value of
`columnField`, with totals at the right and at the bottom. Without `valueField` it counts.

### Charts

| Component | Arguments |
|---|---|
| `BarChart` | `labels, series, [variant: "grouped" \| "stacked" \| "horizontal"], [title]` |
| `LineChart` | `labels, series, [variant: "line" \| "area"], [title]` |
| `AreaChart` | `labels, series, [title]` |
| `PieChart` | `labels, values, [variant: "donut" \| "pie"], [title]` |
| `Series` | `name, values` |

`series` is a list of `Series`, or a plain list of numbers for a single series. A chart shows at
most six series or slices; further ones are summed up. Tapping a mark names its label, series and
value below the chart.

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

Tapping "Show details" sends `details clicked` to the agent. A longer example is
[examples/household.openui](examples/household.openui).
