using Microsoft.UI.Input;
using Microsoft.UI.Xaml.Controls;

namespace SmellsLikeTech.Converter.Desktop.Controls;

public sealed class PlayerVideoViewport : Grid
{
    private readonly InputSystemCursor arrow = InputSystemCursor.Create(InputSystemCursorShape.Arrow);
    public void HideCursor(bool hide) => ProtectedCursor = hide ? null : arrow;
}
