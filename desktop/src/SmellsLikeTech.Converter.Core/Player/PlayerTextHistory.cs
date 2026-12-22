namespace SmellsLikeTech.Converter.Core.Player;

/// <summary>
/// Undo/redo for the Player text editor. Continuous typing becomes one step;
/// replacements and formatting become their own steps. The budget bounds the
/// memory used by large texts, always keeping the most recent step.
/// </summary>
public sealed class PlayerTextHistory(string present, int budget = PlayerTextHistory.Budget, int steps = PlayerTextHistory.Steps)
{
    public const int Steps = 200;
    public const int Budget = 32 * 1024 * 1024;
    private static readonly TimeSpan Group = TimeSpan.FromSeconds(1);
    private readonly List<string> past = [];
    private readonly Stack<string> future = new();
    private DateTimeOffset last = DateTimeOffset.MinValue;

    public string Current { get; private set; } = present;
    public bool CanUndo => past.Count > 0;
    public bool CanRedo => future.Count > 0;

    /// <summary>Records <paramref name="next"/>; <paramref name="group"/> joins it with recent typing.</summary>
    public void Record(string next, DateTimeOffset now, bool group = true)
    {
        if (next == Current) return;
        if (!group || now - last > Group || past.Count == 0) past.Add(Current);
        last = group ? now : DateTimeOffset.MinValue;
        Current = next;
        future.Clear();
        long size = next.Length + past.Sum(text => (long)text.Length);
        while (past.Count > steps || (past.Count > 1 && size > budget))
        {
            size -= past[0].Length;
            past.RemoveAt(0);
        }
    }

    public string? Undo()
    {
        if (past.Count == 0) return null;
        future.Push(Current);
        Current = past[^1];
        past.RemoveAt(past.Count - 1);
        last = DateTimeOffset.MinValue;
        return Current;
    }

    public string? Redo()
    {
        if (!future.TryPop(out var next)) return null;
        past.Add(Current);
        Current = next;
        last = DateTimeOffset.MinValue;
        return Current;
    }

    /// <summary>1-based line and column (in characters) of a UTF-16 offset. Any of CR, LF or CRLF ends a line.</summary>
    public static (int Line, int Column) Position(string text, int offset)
    {
        offset = Math.Clamp(offset, 0, text.Length);
        var line = 1;
        var start = 0;
        for (var index = 0; index < offset; index++)
        {
            if (text[index] == '\r' && index + 1 < text.Length && text[index + 1] == '\n') continue;
            if (text[index] is '\r' or '\n') { line++; start = index + 1; }
        }
        var column = 1;
        for (var index = start; index < offset; index++)
            if (!char.IsLowSurrogate(text[index])) column++;
        return (line, column);
    }
}
