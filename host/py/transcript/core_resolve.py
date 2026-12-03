
def main():
    """argv: agent, foreground pid, its argv (JSON list), its cwd, the pane's shell pid, the terminal's address. Prints one
    JSON line: the session `resolve` proves (`ok`), or why it proves none."""
    agent, pid, argv, cwd, root, terminal = sys.argv[1:7]
    try:
        argv = json.loads(argv)
        if not isinstance(argv, list) or not all(isinstance(part, str) for part in argv):
            return 1
        found = resolve(agent, int(pid), argv, cwd, int(root) if root.isdigit() else None, terminal)
    except Refused as refused:
        print(json.dumps({"ok": False, "reason": refused.code}))
        return 0
    except (OSError, ValueError, KeyError):
        return 1
    found["ok"] = True
    print(json.dumps(found))
    return 0


sys.exit(main())
