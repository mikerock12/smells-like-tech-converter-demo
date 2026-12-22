using SmellsLikeTech.Converter.Core.Player;
using Xunit;

namespace SmellsLikeTech.Converter.Tests;

public sealed class PlayerTextHistoryTests
{
    private static readonly DateTimeOffset Start = new(2026, 12, 11, 12, 0, 0, TimeSpan.Zero);

    [Fact]
    public void Typing_Groups_Replacements_Stand_Alone_And_Redo_Clears()
    {
        var history = new PlayerTextHistory("a");
        history.Record("ab", Start);
        history.Record("abc", Start.AddMilliseconds(500));
        history.Record("ABC", Start.AddMilliseconds(600), group: false);
        Assert.Equal("abc", history.Undo());
        Assert.Equal("a", history.Undo());
        Assert.False(history.CanUndo);
        Assert.Equal("abc", history.Redo());
        history.Record("abcd", Start.AddSeconds(9));
        Assert.False(history.CanRedo);
        Assert.Null(new PlayerTextHistory("x").Undo());
    }

    [Fact]
    public void Budget_Keeps_The_Latest_Step_And_Positions_Count_Characters()
    {
        var history = new PlayerTextHistory("", budget: 10);
        for (var size = 1; size <= 8; size++) history.Record(new string('x', size), Start.AddSeconds(size * 5));
        var steps = 0;
        while (history.Undo() is not null) steps++;
        Assert.Equal(1, steps);
        Assert.Equal((2, 3), PlayerTextHistory.Position("😀a\rbç", 6));
        Assert.Equal((3, 1), PlayerTextHistory.Position("a\r\nb\nc", 5));
        Assert.Equal((1, 1), PlayerTextHistory.Position("abc", -4));
    }
}
