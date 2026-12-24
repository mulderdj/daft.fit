# AI coach (`daft-mcp`)

An AI app on your computer (Claude Code, Gemini CLI, LM Studio) can read your training in DAFT.fit and, if you allow it, plan workouts. DAFT.fit does the calculating and the checking; the AI explains and proposes. It needs no account and no AI key in DAFT.fit.

**You need** the DAFT.fit desktop app (0.3 or newer), open, with your data on this computer, and [Node.js](https://nodejs.org) 20 or newer.

## 1. Create a key

In the desktop app: **Settings**, **Connectors**, **AI Access**. Give the key a name and choose what it may do:

| Allow | The AI can |
| --- | --- |
| Read my training (always) | See your profile, rides, form, progress, plan and workouts |
| Read my health data | Also see HRV, sleep, resting heart rate, weight and readiness from them |
| Change my plan | Add, move and remove planned workouts |
| Write notes on my rides | Add notes to a ride, marked as written by AI. It can't change your own notes; you can delete its notes |

The key (`dft_...`) is shown once; DAFT.fit keeps only a hash of it. It is for one rider. **Remove** stops it at once.

No key can delete or change rides, your FTP, settings or connections, or read your `nsec` or your Garmin and intervals.icu keys.

**Where your data goes:** what the AI reads goes to that AI's provider. With a local model (LM Studio) it stays on your computer. With intervals.icu connected, changes to your plan go there at the next sync.

## 2. Connect your AI app

The desktop app puts the MCP server in its data folder when you create a key:

| | Data folder | File in it |
| --- | --- | --- |
| Linux | `~/.local/share/daft-fit` | `ai/daft-mcp.mjs` |
| Windows | `%APPDATA%\DAFT.fit` | `ai\daft-mcp.mjs` |
| macOS | `~/Library/Application Support/DAFT.fit` | `ai/daft-mcp.mjs` |

The app shows the finished command with your key when you create one. `DAFT_DATA_DIR` is the data folder. Write both paths in full in the settings below. This was tried on Linux only. From a checkout of this repository, `server/mcp/index.mjs` works too (after `npm install`).

**Claude Code**

```sh
claude mcp add daft-fit -e DAFT_MCP_TOKEN=dft_your_key -e DAFT_DATA_DIR=/home/you/.local/share/daft-fit -- node /home/you/.local/share/daft-fit/ai/daft-mcp.mjs
```

**Gemini CLI** (`~/.gemini/settings.json`) and **LM Studio** (`mcp.json`)

```json
{
  "mcpServers": {
    "daft-fit": {
      "command": "node",
      "args": ["/home/you/.local/share/daft-fit/ai/daft-mcp.mjs"],
      "env": { "DAFT_MCP_TOKEN": "dft_your_key", "DAFT_DATA_DIR": "/home/you/.local/share/daft-fit" }
    }
  }
}
```

The AI app keeps the key in its own settings file, so don't share or commit that file.

Web versions of AI apps can't connect: the server works only on this computer.

## 3. Ask

Ask in your own words, or pick a prompt:

| Prompt | Does |
| --- | --- |
| `ride_debrief` | Goes through one ride (the latest, or an id) |
| `weekly_review` | Goes through a week: volume, intensity, plan, form, recovery |
| `training_plan` | Builds a block towards a goal and plans it after you agree |

## Tools

Units are in the names (`_s`, `_w`, `_bpm`, `_pct`), days are `YYYY-MM-DD`. Answers are summaries, never second-by-second data.

| Tool | Needs | Does |
| --- | --- | --- |
| `get_athlete` | read | FTP, weight, rider model, power profile, readiness |
| `list_rides` | read | Rides in a period, with load |
| `get_ride_analysis` | read | One ride: intervals, planned against done, zones, W′, climbs, splits |
| `get_form` | read | Fitness, fatigue, form and the forecast |
| `get_progress` | read | Volume, intensity, power curve, efficiency, running |
| `get_plan` | read | Planned workouts, goal events, training phases |
| `list_workouts` | read | Your library, built-in workouts and tests |
| `get_health` | health | HRV, resting heart rate, sleep and more, per day with the source |
| `add_ride_note` | notes | Adds a note to a ride |
| `plan_workout` | plan | Adds one workout |
| `move_planned` | plan | Moves one |
| `remove_planned` | plan | Removes one |
| `propose_plan` | plan | Checks a block of up to 16 weeks; stores nothing |
| `apply_plan` | plan | Stores a block that passed: all of it, or nothing |

`apply_plan` gets the whole proposal again with its `proposal_id`. It refuses a proposal that differs from the checked one, and one that is out of date because your rides, plan, FTP, readiness or the day changed.

## What DAFT.fit checks before planning

| Rule | Limit |
| --- | --- |
| Steps | 30–200 % FTP, or free riding. The built-in ramp test goes higher, so plan that one yourself |
| Day | At most 6 h and one workout; not in the past, not over a year ahead |
| Yours stays yours | Never on a ridden day. Ridden, missed and intervals.icu workouts are not moved, replaced or removed |
| Ramp | Fitness (CTL) up at most 8 a week |
| Recovery | At least every 4th week easier: at most 75 % of the hardest of the 3 before it |
| Rest | At least one day a week without training |
| Hard days | No two days in a row above 90 TSS, unless you say it is fine |
| Base weeks | At least 75 % of the time in Z1–Z2 |
| Readiness | Nothing hard today unless you are ready |

Removing a workout is not checked against the training rules. These rules catch mistakes; they are not medical advice.

## When it doesn't work

| Message | Do |
| --- | --- |
| DAFT.fit is not open on this computer, or it has no AI access key | Open the desktop app and look at **Settings**, **Connectors**, **AI Access** |
| This key may not read health data, may not change the plan, or may not write notes | Create a key that may |
| Another rider is open | Switch to the key's rider in the app |
| The file of a ride is not on this computer | Only the summary is known here |

With a phone connected to the app ([how](user-guide.md#your-phone-and-your-computer)), its rides, plan and ratings are included. Its health data is too, if you allowed that on the phone and the key may read health data. Plan changes go to the phone if it allows **Edit plan**, notes if it allows **Sync rides**; until then they wait.
