using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace GameDesk.Cyber.Launcher.Services;

/// <summary>
/// Starts a game suspended, assigns it to a Windows Job Object, and only then
/// resumes it. This closes the race where a game could spawn a child process
/// before it had been assigned to the job.
/// </summary>
public sealed class TrackedGameProcess : IDisposable
{
    private const uint CreateSuspended = 0x00000004;
    private const uint CreateUnicodeEnvironment = 0x00000400;
    private const uint JobObjectLimitKillOnJobClose = 0x00002000;
    private const int JobObjectExtendedLimitInformationClass = 9;
    private const uint Infinite = 0xFFFFFFFF;
    private SafeJobHandle? _jobHandle;

    private TrackedGameProcess(Process process, SafeJobHandle jobHandle)
    {
        Process = process;
        _jobHandle = jobHandle;
    }

    public Process Process { get; }

    public static TrackedGameProcess Start(ProcessStartInfo startInfo)
    {
        ArgumentNullException.ThrowIfNull(startInfo);
        if (!OperatingSystem.IsWindows())
            throw new PlatformNotSupportedException("Game process containment requires Windows.");

        ValidateStartInfo(startInfo);

        var job = CreateJobObject(IntPtr.Zero, null);
        if (job.IsInvalid)
        {
            var error = new Win32Exception(Marshal.GetLastWin32Error());
            job.Dispose();
            throw new InvalidOperationException("Windows could not create a game process containment job.", error);
        }

        IntPtr environmentBlock = IntPtr.Zero;
        ProcessInformation processInfo = default;
        Process? process = null;
        var processCreated = false;
        var processResumed = false;

        try
        {
            var limits = new JobObjectExtendedLimitInformation
            {
                BasicLimitInformation = new JobObjectBasicLimitInformation
                {
                    LimitFlags = JobObjectLimitKillOnJobClose
                }
            };

            if (!SetInformationJobObject(
                    job,
                    JobObjectExtendedLimitInformationClass,
                    ref limits,
                    checked((uint)Marshal.SizeOf<JobObjectExtendedLimitInformation>())))
            {
                throw new Win32Exception(
                    Marshal.GetLastWin32Error(),
                    "Windows could not enable automatic game-process cleanup.");
            }

            environmentBlock = BuildEnvironmentBlock(startInfo.Environment);
            var commandLine = BuildCommandLine(startInfo);
            var startupInfo = new StartupInfo
            {
                Size = Marshal.SizeOf<StartupInfo>()
            };

            var workingDirectory = string.IsNullOrWhiteSpace(startInfo.WorkingDirectory)
                ? Environment.CurrentDirectory
                : Path.GetFullPath(startInfo.WorkingDirectory);

            if (!CreateProcessW(
                    startInfo.FileName,
                    commandLine,
                    IntPtr.Zero,
                    IntPtr.Zero,
                    inheritHandles: false,
                    CreateSuspended | CreateUnicodeEnvironment,
                    environmentBlock,
                    workingDirectory,
                    ref startupInfo,
                    out processInfo))
            {
                throw new Win32Exception(
                    Marshal.GetLastWin32Error(),
                    "Windows could not create the game process in a suspended state.");
            }

            processCreated = true;

            // The process has not executed a single instruction yet. Assign it
            // before resuming so every child it creates inherits the same job.
            if (!AssignProcessToJobObject(job, processInfo.Process))
            {
                throw new Win32Exception(
                    Marshal.GetLastWin32Error(),
                    "Windows could not place the suspended game inside the managed process job.");
            }

            process = System.Diagnostics.Process.GetProcessById(checked((int)processInfo.ProcessId));

            var previousSuspendCount = ResumeThread(processInfo.Thread);
            if (previousSuspendCount == uint.MaxValue)
            {
                throw new Win32Exception(
                    Marshal.GetLastWin32Error(),
                    "Windows could not resume the contained game process.");
            }

            processResumed = true;
            return new TrackedGameProcess(process, job);
        }
        catch
        {
            process?.Dispose();
            if (processCreated && !processResumed)
            {
                // Assignment may have failed, in which case closing the job
                // alone would not own this still-suspended process.
                TerminateProcess(processInfo.Process, 1);
                WaitForSingleObject(processInfo.Process, 5_000);
            }

            job.Dispose();
            throw;
        }
        finally
        {
            if (processInfo.Thread != IntPtr.Zero)
                CloseHandle(processInfo.Thread);
            if (processInfo.Process != IntPtr.Zero)
                CloseHandle(processInfo.Process);
            if (environmentBlock != IntPtr.Zero)
                Marshal.FreeHGlobal(environmentBlock);
        }
    }

    /// <summary>
    /// Closes the Job Object handle. Windows terminates every process still
    /// assigned to the job because KILL_ON_JOB_CLOSE is enabled.
    /// </summary>
    public void Terminate()
    {
        Interlocked.Exchange(ref _jobHandle, null)?.Dispose();
    }

    public void Dispose()
    {
        Terminate();
        Process.Dispose();
        GC.SuppressFinalize(this);
    }

    private static void ValidateStartInfo(ProcessStartInfo startInfo)
    {
        if (string.IsNullOrWhiteSpace(startInfo.FileName) ||
            !Path.IsPathFullyQualified(startInfo.FileName) ||
            startInfo.FileName.IndexOfAny(['\0', '"']) >= 0 ||
            !string.Equals(Path.GetExtension(startInfo.FileName), ".exe", StringComparison.OrdinalIgnoreCase))
        {
            throw new ArgumentException("The game executable must be a full local Windows EXE path.", nameof(startInfo));
        }

        if (startInfo.UseShellExecute ||
            startInfo.RedirectStandardInput ||
            startInfo.RedirectStandardOutput ||
            startInfo.RedirectStandardError ||
            !string.IsNullOrEmpty(startInfo.UserName) ||
            !string.IsNullOrEmpty(startInfo.Verb))
        {
            throw new NotSupportedException(
                "Contained game launch does not support shell execution, redirected streams, alternate credentials, or shell verbs.");
        }

        if (startInfo.Arguments.IndexOf('\0') >= 0 ||
            startInfo.ArgumentList.Any(argument => argument.IndexOf('\0') >= 0))
        {
            throw new ArgumentException("Game launch arguments contain an invalid null character.", nameof(startInfo));
        }

        if (!string.IsNullOrWhiteSpace(startInfo.WorkingDirectory) &&
            (!Path.IsPathFullyQualified(startInfo.WorkingDirectory) ||
             !Directory.Exists(startInfo.WorkingDirectory)))
        {
            throw new ArgumentException("The game working directory must be an existing full local path.", nameof(startInfo));
        }
    }

    private static StringBuilder BuildCommandLine(ProcessStartInfo startInfo)
    {
        var executable = QuoteWindowsArgument(startInfo.FileName);
        var arguments = startInfo.ArgumentList.Count > 0
            ? string.Join(" ", startInfo.ArgumentList.Select(QuoteWindowsArgument))
            : startInfo.Arguments;

        return new StringBuilder(string.IsNullOrEmpty(arguments)
            ? executable
            : executable + " " + arguments);
    }

    // Implements the Windows CRT command-line quoting rules for argv[0] and
    // ProcessStartInfo.ArgumentList entries. Raw Arguments remain untouched.
    private static string QuoteWindowsArgument(string value)
    {
        if (value.Length > 0 && !value.Any(char.IsWhiteSpace) && !value.Contains('"'))
            return value;

        var result = new StringBuilder(value.Length + 2);
        result.Append('"');
        var backslashes = 0;

        foreach (var character in value)
        {
            if (character == '\\')
            {
                backslashes++;
                continue;
            }

            if (character == '"')
            {
                result.Append('\\', backslashes * 2 + 1);
                result.Append('"');
                backslashes = 0;
                continue;
            }

            result.Append('\\', backslashes);
            backslashes = 0;
            result.Append(character);
        }

        result.Append('\\', backslashes * 2);
        result.Append('"');
        return result.ToString();
    }

    private static IntPtr BuildEnvironmentBlock(IDictionary<string, string?> environment)
    {
        var entries = environment
            .Where(pair => pair.Value is not null)
            .OrderBy(pair => pair.Key, StringComparer.OrdinalIgnoreCase)
            .Select(pair =>
            {
                var equalsIndex = pair.Key.IndexOf('=');
                if (pair.Key.Length == 0 ||
                    pair.Key.Contains('\0') ||
                    pair.Value!.Contains('\0') ||
                    equalsIndex > 0 ||
                    (equalsIndex == 0 && pair.Key.IndexOf('=', 1) >= 0))
                {
                    throw new ArgumentException("The game environment contains an invalid variable.");
                }

                return pair.Key + "=" + pair.Value;
            });

        // CreateProcess expects a Unicode environment block with a double-null
        // terminator. ProcessStartInfo.Environment already contains inherited
        // variables plus the per-session TEMP/cache overrides.
        var block = string.Join("\0", entries) + "\0\0";
        return Marshal.StringToHGlobalUni(block);
    }

    [DllImport("kernel32.dll", EntryPoint = "CreateJobObjectW", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern SafeJobHandle CreateJobObject(IntPtr jobAttributes, string? name);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetInformationJobObject(
        SafeJobHandle job,
        int jobObjectInformationClass,
        ref JobObjectExtendedLimitInformation jobObjectInformation,
        uint jobObjectInformationLength);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool AssignProcessToJobObject(SafeJobHandle job, IntPtr process);

    [DllImport("kernel32.dll", EntryPoint = "CreateProcessW", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CreateProcessW(
        string applicationName,
        StringBuilder commandLine,
        IntPtr processAttributes,
        IntPtr threadAttributes,
        [MarshalAs(UnmanagedType.Bool)] bool inheritHandles,
        uint creationFlags,
        IntPtr environment,
        string currentDirectory,
        ref StartupInfo startupInfo,
        out ProcessInformation processInformation);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint ResumeThread(IntPtr thread);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool TerminateProcess(IntPtr process, uint exitCode);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern uint WaitForSingleObject(IntPtr handle, uint milliseconds);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr handle);

    private sealed class SafeJobHandle : SafeHandleZeroOrMinusOneIsInvalid
    {
        public SafeJobHandle() : base(ownsHandle: true) { }

        protected override bool ReleaseHandle() => CloseHandle(handle);
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct StartupInfo
    {
        public int Size;
        public IntPtr Reserved;
        public IntPtr Desktop;
        public IntPtr Title;
        public int X;
        public int Y;
        public int XSize;
        public int YSize;
        public int XCountChars;
        public int YCountChars;
        public int FillAttribute;
        public int Flags;
        public ushort ShowWindow;
        public ushort Reserved2Size;
        public IntPtr Reserved2;
        public IntPtr StdInput;
        public IntPtr StdOutput;
        public IntPtr StdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ProcessInformation
    {
        public IntPtr Process;
        public IntPtr Thread;
        public uint ProcessId;
        public uint ThreadId;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectBasicLimitInformation
    {
        public long PerProcessUserTimeLimit;
        public long PerJobUserTimeLimit;
        public uint LimitFlags;
        public UIntPtr MinimumWorkingSetSize;
        public UIntPtr MaximumWorkingSetSize;
        public uint ActiveProcessLimit;
        public UIntPtr Affinity;
        public uint PriorityClass;
        public uint SchedulingClass;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct IoCounters
    {
        public ulong ReadOperationCount;
        public ulong WriteOperationCount;
        public ulong OtherOperationCount;
        public ulong ReadTransferCount;
        public ulong WriteTransferCount;
        public ulong OtherTransferCount;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct JobObjectExtendedLimitInformation
    {
        public JobObjectBasicLimitInformation BasicLimitInformation;
        public IoCounters IoInfo;
        public UIntPtr ProcessMemoryLimit;
        public UIntPtr JobMemoryLimit;
        public UIntPtr PeakProcessMemoryUsed;
        public UIntPtr PeakJobMemoryUsed;
    }
}
