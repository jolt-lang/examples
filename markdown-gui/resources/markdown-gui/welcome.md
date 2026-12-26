# Markdown GUI

This window is drawn from markdown. **Post** a document to the server and it
replaces this one live:

```sh
curl -X POST --data-binary @examples/profile.md http://localhost:3000/
```

## What it reads

- CommonMark: paragraphs, *emphasis*, `code`, [links](https://commonmark.org)
- GitHub's tables, task lists and `> [!NOTE]` callouts
- Widgets: a form is written as tags, and its fields are the signals it sends

> [!NOTE]
> The server owns the state. What you type here is sent back when you submit.

| Widget | Draws |
|---|---|
| `<input>` | a text field |
| `<checkbox>` | a checkbox |
| `<button submit>` | posts the form |

## Try it

<form id="feedback">
<input bind="name" label="Name" placeholder="Your name" />
<checkbox bind="likes-it">I like this</checkbox>
<button submit>Send</button>
</form>

The values arrive on the server's console.
