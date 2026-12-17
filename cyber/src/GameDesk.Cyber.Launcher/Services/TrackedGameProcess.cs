using System.ComponentModel;
using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace GameDesk.Cyber.Launcher.Services;

/// <summary>
/// Owns a Windows Job Object for one launched game. Closing the job terminates
/// the game's process tree, including descendants that outlive the main EXE.
/// </summary>
public sealed class TrackedGameProcess : IDisposable
{
    private const uint JobObjectLimitKillOnJobClose = 0x00002000;
    private const int JobObjectExtendedLimitInformationClass = 9;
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

        var job = CreateJobObject(IntPtr.Zero, null);
        if (job.IsInvalid)
        {
            var error = new Win32Exception(Marshal.GetLastWin32Error());
            job.Dispose();
            throw new InvalidOperationException("Windows could not create a game process containment job.", error);
        }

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

            var process = Process.Start(startInfo)
                ?? throw new InvalidOperationException("Windows could not start the selected game.");

            try
            {
                if (!AssignProcessToJobObject(job, process.Handle))
                {
                    var error = new Win32Exception(
                        Marshal.GetLastWin32Error(),
                        "Windows could not place the game inside the managed process job.");

                    try
                    {
                        if (!process.HasExited)
                        {
                            process.Kill(entireProcessTree: true);
                            process.WaitForExit(5_000);
                        }
                    }
                    catch (Exception)
                    {
                        // Best-effort cleanup of a process that could not be contained.
                    }

                    throw new InvalidOperationException(
                        "The game was stopped because Windows could not guarantee process cleanup.",
                        error);
                }

                return new TrackedGameProcess(process, job);
            }
            catch
            {
                process.Dispose();
                throw;
            }
        }
        catch
        {
            job.Dispose();
            throw;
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

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr handle);

    private sealed class SafeJobHandle : SafeHandleZeroOrMinusOneIsInvalid
    {
        public SafeJobHandle() : base(ownsHandle: true) { }

        protected override bool ReleaseHandle() => CloseHandle(handle);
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
