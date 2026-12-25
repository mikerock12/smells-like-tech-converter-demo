using System.Runtime.InteropServices;

namespace SmellsLikeTech.Converter.Desktop.Services;

/// <summary>
/// Ícone leve na bandeja do sistema (System Tray) do Windows via Win32 puro (`Shell_NotifyIconW`)
/// sem depender de WinForms. Mostra tooltip ao vivo com porcentagem e tempo estimado restante do
/// SLT Cloud Sync, envia balão discreto ao iniciar/concluir e oferece clique para reabrir ou cancelar,
/// mantendo a sincronização visível e ininterrupta mesmo com a janela minimizada ou em outra aba.
/// </summary>
internal sealed class CloudSyncTrayIcon : IDisposable
{
    private const uint NimAdd = 0x00000000;
    private const uint NimModify = 0x00000001;
    private const uint NimDelete = 0x00000002;
    private const uint NifMessage = 0x00000001;
    private const uint NifIcon = 0x00000002;
    private const uint NifTip = 0x00000004;
    private const uint NifInfo = 0x00000010;
    private const uint NiifInfo = 0x00000001;
    private const uint NiifWarning = 0x00000002;
    private const uint NiifNoSound = 0x00000010;

    private const uint WmApp = 0x8000;
    private const uint WmTray = WmApp + 1;
    private const uint WmCustomRun = WmApp + 2;
    private const uint WmQuit = 0x0012;
    private const uint WmLButtonUp = 0x0202;
    private const uint WmLButtonDblClk = 0x0203;
    private const uint WmRButtonUp = 0x0205;
    private const uint NinBalloonUserClick = 0x0405;

    private const uint MfString = 0x00000000;
    private const uint MfSeparator = 0x00000800;
    private const uint MfGrayed = 0x00000001;
    private const uint TpmRightButton = 0x0002;
    private const uint TpmReturnCmd = 0x0100;
    private const uint ImageIcon = 1;
    private const uint LrLoadFromFile = 0x00000010;
    private const uint LrDefaultSize = 0x00000040;

    private const uint CmdOpen = 1001;
    private const uint CmdCancel = 1002;

    private readonly string iconPath;
    private readonly Action onOpenCloudSync;
    private readonly Action onCancelSync;
    private readonly Queue<Action> pending = new();
    private readonly object gate = new();
    private readonly ManualResetEventSlim ready = new(false);
    private readonly Thread loopThread;
    private readonly WndProcDelegate wndProcDelegate;

    private nint hwnd;
    private nint hIcon;
    private bool iconAdded;
    private bool disposed;
    private volatile bool syncActive;
    private volatile string currentTooltip = "SLT Cloud — pronto";

    private readonly string openLabel, cancelLabel;

    public CloudSyncTrayIcon(string iconPath, Action onOpenCloudSync, Action onCancelSync, string openLabel = "Abrir SLT Cloud", string cancelLabel = "Cancelar sincronização")
    {
        this.openLabel = openLabel;
        this.cancelLabel = cancelLabel;
        this.iconPath = iconPath;
        this.onOpenCloudSync = onOpenCloudSync;
        this.onCancelSync = onCancelSync;
        wndProcDelegate = WndProc;
        loopThread = new Thread(MessageLoop)
        {
            IsBackground = true,
            Name = "slt-cloud-tray",
        };
        loopThread.Start();
        ready.Wait(TimeSpan.FromSeconds(2));
    }

    public void UpdateProgress(string tooltip, bool active, string? balloonTitle = null, string? balloonText = null, bool warning = false)
    {
        if (disposed) return;
        syncActive = active;
        currentTooltip = Truncate(tooltip, 120);
        Post(() =>
        {
            EnsureIconAdded();
            if (!iconAdded) return;
            var nid = CreateData();
            nid.uFlags = NifTip | (balloonTitle is not null && balloonText is not null ? NifInfo : 0u);
            nid.szTip = currentTooltip;
            if (balloonTitle is not null && balloonText is not null)
            {
                nid.szInfoTitle = Truncate(balloonTitle, 60);
                nid.szInfo = Truncate(balloonText, 250);
                nid.dwInfoFlags = (warning ? NiifWarning : NiifInfo) | NiifNoSound;
            }
            Shell_NotifyIconW(NimModify, ref nid);
        });
    }

    public void ShowBalloonAndHideLater(string title, string text, bool warning = false)
    {
        if (disposed) return;
        syncActive = false;
        currentTooltip = Truncate(title, 120);
        Post(() =>
        {
            EnsureIconAdded();
            if (!iconAdded) return;
            var nid = CreateData();
            nid.uFlags = NifTip | NifInfo;
            nid.szTip = currentTooltip;
            nid.szInfoTitle = Truncate(title, 60);
            nid.szInfo = Truncate(text, 250);
            nid.dwInfoFlags = (warning ? NiifWarning : NiifInfo) | NiifNoSound;
            Shell_NotifyIconW(NimModify, ref nid);
        });
    }

    public void Hide()
    {
        if (disposed) return;
        syncActive = false;
        Post(RemoveIcon);
    }

    private void Post(Action action)
    {
        if (disposed || hwnd == 0) return;
        lock (gate) { pending.Enqueue(action); }
        PostMessageW(hwnd, WmCustomRun, 0, 0);
    }

    private void MessageLoop()
    {
        var className = $"SLTCloudTray_{Guid.NewGuid():N}";
        var wc = new WndClassEx
        {
            cbSize = (uint)Marshal.SizeOf<WndClassEx>(),
            lpfnWndProc = wndProcDelegate,
            hInstance = GetModuleHandleW(null),
            lpszClassName = className,
        };
        if (RegisterClassExW(ref wc) == 0)
        {
            ready.Set();
            return;
        }
        hwnd = CreateWindowExW(0, className, "SLTCloudTray", 0, 0, 0, 0, 0, 0, 0, wc.hInstance, 0);
        if (File.Exists(iconPath))
        {
            hIcon = LoadImageW(0, iconPath, ImageIcon, 16, 16, LrLoadFromFile | LrDefaultSize);
        }
        if (hIcon == 0) hIcon = LoadIconW(0, (nint)32512); // IDI_APPLICATION
        ready.Set();

        while (GetMessageW(out var msg, 0, 0, 0) > 0)
        {
            TranslateMessage(ref msg);
            DispatchMessageW(ref msg);
        }

        RemoveIcon();
        if (hIcon != 0) DestroyIcon(hIcon);
        if (hwnd != 0) DestroyWindow(hwnd);
        UnregisterClassW(className, wc.hInstance);
    }

    private void EnsureIconAdded()
    {
        if (iconAdded || hwnd == 0) return;
        var nid = CreateData();
        nid.uFlags = NifMessage | NifIcon | NifTip;
        nid.uCallbackMessage = WmTray;
        nid.hIcon = hIcon;
        nid.szTip = currentTooltip;
        iconAdded = Shell_NotifyIconW(NimAdd, ref nid);
    }

    private void RemoveIcon()
    {
        if (!iconAdded || hwnd == 0) return;
        var nid = CreateData();
        Shell_NotifyIconW(NimDelete, ref nid);
        iconAdded = false;
    }

    private NotifyIconData CreateData() => new()
    {
        cbSize = (uint)Marshal.SizeOf<NotifyIconData>(),
        hWnd = hwnd,
        uID = 1,
        szTip = "",
        szInfo = "",
        szInfoTitle = "",
    };

    private nint WndProc(nint hWnd, uint msg, nuint wParam, nint lParam)
    {
        if (msg == WmCustomRun)
        {
            while (true)
            {
                Action? next;
                lock (gate) { next = pending.Count > 0 ? pending.Dequeue() : null; }
                if (next is null) break;
                try { next(); } catch { }
            }
            return 0;
        }

        if (msg == WmTray)
        {
            var evt = (uint)(lParam & 0xFFFF);
            if (evt is WmLButtonUp or WmLButtonDblClk or NinBalloonUserClick)
            {
                try { onOpenCloudSync(); } catch { }
                return 0;
            }
            if (evt == WmRButtonUp)
            {
                ShowContextMenu();
                return 0;
            }
        }

        return DefWindowProcW(hWnd, msg, wParam, lParam);
    }

    private void ShowContextMenu()
    {
        var menu = CreatePopupMenu();
        if (menu == 0) return;
        try
        {
            AppendMenuW(menu, MfString | MfGrayed, 0, currentTooltip);
            AppendMenuW(menu, MfSeparator, 0, null);
            AppendMenuW(menu, MfString, CmdOpen, Linguagem.T(openLabel));
            if (syncActive)
            {
                AppendMenuW(menu, MfString, CmdCancel, Linguagem.T(cancelLabel));
            }
            GetCursorPos(out var pt);
            SetForegroundWindow(hwnd);
            var cmd = TrackPopupMenuEx(menu, TpmRightButton | TpmReturnCmd, pt.X, pt.Y, hwnd, 0);
            if (cmd == CmdOpen) onOpenCloudSync();
            else if (cmd == CmdCancel) onCancelSync();
        }
        finally
        {
            DestroyMenu(menu);
        }
    }

    private static string Truncate(string text, int max) =>
        text.Length <= max ? text : text[..(max - 1)] + "…";

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        if (hwnd != 0) PostMessageW(hwnd, WmQuit, 0, 0);
        ready.Dispose();
    }

    private delegate nint WndProcDelegate(nint hWnd, uint msg, nuint wParam, nint lParam);

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct WndClassEx
    {
        public uint cbSize;
        public uint style;
        public WndProcDelegate lpfnWndProc;
        public int cbClsExtra;
        public int cbWndExtra;
        public nint hInstance;
        public nint hIcon;
        public nint hCursor;
        public nint hbrBackground;
        public string? lpszMenuName;
        public string lpszClassName;
        public nint hIconSm;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct Msg
    {
        public nint hwnd;
        public uint message;
        public nuint wParam;
        public nint lParam;
        public uint time;
        public Point pt;
        public uint lPrivate;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct Point
    {
        public int X;
        public int Y;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct NotifyIconData
    {
        public uint cbSize;
        public nint hWnd;
        public uint uID;
        public uint uFlags;
        public uint uCallbackMessage;
        public nint hIcon;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)]
        public string szTip;
        public uint dwState;
        public uint dwStateMask;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 256)]
        public string szInfo;
        public uint uTimeoutOrVersion;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 64)]
        public string szInfoTitle;
        public uint dwInfoFlags;
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern bool Shell_NotifyIconW(uint dwMessage, ref NotifyIconData lpData);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    private static extern nint GetModuleHandleW(string? lpModuleName);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern ushort RegisterClassExW(ref WndClassEx lpwcx);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool UnregisterClassW(string lpClassName, nint hInstance);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern nint CreateWindowExW(
        uint dwExStyle, string lpClassName, string lpWindowName, uint dwStyle,
        int x, int y, int nWidth, int nHeight, nint hWndParent, nint hMenu, nint hInstance, nint lpParam);

    [DllImport("user32.dll")]
    private static extern bool DestroyWindow(nint hWnd);

    [DllImport("user32.dll")]
    private static extern int GetMessageW(out Msg lpMsg, nint hWnd, uint wMsgFilterMin, uint wMsgFilterMax);

    [DllImport("user32.dll")]
    private static extern bool TranslateMessage(ref Msg lpMsg);

    [DllImport("user32.dll")]
    private static extern nint DispatchMessageW(ref Msg lpMsg);

    [DllImport("user32.dll")]
    private static extern nint DefWindowProcW(nint hWnd, uint uMsg, nuint wParam, nint lParam);

    [DllImport("user32.dll")]
    private static extern bool PostMessageW(nint hWnd, uint msg, nuint wParam, nint lParam);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern nint LoadImageW(nint hInst, string name, uint type, int cx, int cy, uint fuLoad);

    [DllImport("user32.dll")]
    private static extern nint LoadIconW(nint hInstance, nint lpIconName);

    [DllImport("user32.dll")]
    private static extern bool DestroyIcon(nint hIcon);

    [DllImport("user32.dll")]
    private static extern nint CreatePopupMenu();

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern bool AppendMenuW(nint hMenu, uint uFlags, nuint uIDNewItem, string? lpNewItem);

    [DllImport("user32.dll")]
    private static extern uint TrackPopupMenuEx(nint hMenu, uint uFlags, int x, int y, nint hWnd, nint lptpm);

    [DllImport("user32.dll")]
    private static extern bool DestroyMenu(nint hMenu);

    [DllImport("user32.dll")]
    private static extern bool GetCursorPos(out Point lpPoint);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(nint hWnd);
}
