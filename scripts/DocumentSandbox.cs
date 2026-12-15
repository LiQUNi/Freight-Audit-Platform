using System;
using System.IO;
using System.Text;
using System.Threading;
using System.Runtime.InteropServices;

// Windows-only launcher. The child is assigned while suspended so every parser
// and OCR descendant is inside the aggregate memory limit before it can execute.
class DocumentSandbox {
    [StructLayout(LayoutKind.Sequential)] struct BasicLimits {
        public long ProcessTime,JobTime; public uint Flags; public UIntPtr MinWorkingSet,MaxWorkingSet;
        public uint ActiveProcessLimit; public UIntPtr Affinity; public uint PriorityClass,SchedulingClass;
    }
    [StructLayout(LayoutKind.Sequential)] struct IoCounters {public ulong ReadOps,WriteOps,OtherOps,ReadBytes,WriteBytes,OtherBytes;}
    [StructLayout(LayoutKind.Sequential)] struct ExtendedLimits {
        public BasicLimits Basic; public IoCounters Io; public UIntPtr ProcessMemory,JobMemory,PeakProcessMemory,PeakJobMemory;
    }
    [StructLayout(LayoutKind.Sequential,CharSet=CharSet.Unicode)] struct StartupInfo {
        public uint Size; public string Reserved,Desktop,Title; public uint X,Y,XSize,YSize,XCount,YCount,Fill,Flags;
        public ushort ShowWindow,Reserved2; public IntPtr ReservedPtr,Input,Output,Error;
    }
    [StructLayout(LayoutKind.Sequential)] struct ProcessInfo {public IntPtr Process,Thread; public uint ProcessId,ThreadId;}
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern IntPtr CreateJobObject(IntPtr attrs,string name);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool SetInformationJobObject(IntPtr job,int type,ref ExtendedLimits data,uint size);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool QueryInformationJobObject(IntPtr job,int type,out ExtendedLimits data,uint size,IntPtr returned);
    [DllImport("kernel32.dll",EntryPoint="QueryInformationJobObject",SetLastError=true)] static extern bool JobProcesses(IntPtr job,int type,IntPtr data,uint size,IntPtr returned);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool AssignProcessToJobObject(IntPtr job,IntPtr process);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool TerminateJobObject(IntPtr job,uint code);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern bool CreateProcess(string app,StringBuilder command,IntPtr processAttrs,IntPtr threadAttrs,bool inherit,uint flags,IntPtr env,string cwd,ref StartupInfo startup,out ProcessInfo process);
    [DllImport("kernel32.dll",SetLastError=true)] static extern uint ResumeThread(IntPtr thread);
    [DllImport("kernel32.dll",SetLastError=true)] static extern uint WaitForSingleObject(IntPtr handle,uint millis);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool GetExitCodeProcess(IntPtr process,out uint code);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool TerminateProcess(IntPtr process,uint code);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);
    static string Quote(string value) {
        var result=new StringBuilder("\"");int slashes=0;
        foreach(char c in value){
            if(c=='\\'){slashes++;continue;}
            if(c=='\"'){result.Append('\\',slashes*2+1);result.Append(c);slashes=0;continue;}
            result.Append('\\',slashes);slashes=0;result.Append(c);
        }
        result.Append('\\',slashes*2);return result.Append('"').ToString();
    }
    static long DiskUsage(string directory) {
        long total=0;
        foreach(string path in Directory.EnumerateFiles(directory,"*",SearchOption.AllDirectories)){
            try{total+=new FileInfo(path).Length;}catch(FileNotFoundException){}
            if(total>536870912)return total;
        }
        return total;
    }
    static long Rss(IntPtr job,IntPtr processes) {
        if(!JobProcesses(job,3,processes,72,IntPtr.Zero))return 0;
        int count=Math.Min(Marshal.ReadInt32(processes,4),8);long total=0;
        for(int i=0;i<count;i++){
            int pid=(int)Marshal.ReadInt64(processes,8+i*8);
            try{using(var process=System.Diagnostics.Process.GetProcessById(pid))total+=process.WorkingSet64;}
            catch(ArgumentException){}
            catch(InvalidOperationException){}
            catch(System.ComponentModel.Win32Exception){}
        }
        return total;
    }
    static int Main(string[] args) {
        if(args.Length<3)return 2;
        string directory=Path.GetFullPath(args[0]);string executable=Path.GetFullPath(args[1]);
        if(!Directory.Exists(directory)||!File.Exists(executable))return 2;
        IntPtr job=CreateJobObject(IntPtr.Zero,null);ProcessInfo process=new ProcessInfo();
        string reason="LAUNCH_FAILED";uint code=1;ulong peak=0;long diskPeak=0,rssPeak=0;
        IntPtr processes=Marshal.AllocHGlobal(72);
        try{
            if(job==IntPtr.Zero)throw new InvalidOperationException("JOB_CREATE");
            var limits=new ExtendedLimits();
            limits.Basic.Flags=0x200|0x2000|0x8; // aggregate job memory, kill on close, process count
            // Reserve 64 MiB of the 512 MiB total budget for mapped libraries and
            // Windows memory accounting overhead observed in the fault probe.
            limits.Basic.ActiveProcessLimit=8;limits.JobMemory=(UIntPtr)469762048UL;
            if(!SetInformationJobObject(job,9,ref limits,(uint)Marshal.SizeOf(typeof(ExtendedLimits))))throw new InvalidOperationException("JOB_LIMIT");
            var command=new StringBuilder(Quote(executable));
            for(int i=2;i<args.Length;i++)command.Append(' ').Append(Quote(args[i]));
            var startup=new StartupInfo();startup.Size=(uint)Marshal.SizeOf(typeof(StartupInfo));
            if(!CreateProcess(executable,command,IntPtr.Zero,IntPtr.Zero,false,0x4|0x08000000,IntPtr.Zero,directory,ref startup,out process))throw new InvalidOperationException("PROCESS_CREATE");
            if(!AssignProcessToJobObject(job,process.Process)){TerminateProcess(process.Process,23);throw new InvalidOperationException("JOB_ASSIGN");}
            File.WriteAllText(Path.Combine(directory,"worker.pid"),process.ProcessId.ToString(),new UTF8Encoding(false));
            if(ResumeThread(process.Thread)==0xffffffff)throw new InvalidOperationException("PROCESS_RESUME");
            reason="EXITED";var timer=System.Diagnostics.Stopwatch.StartNew();
            for(;;){
                ExtendedLimits current;
                if(QueryInformationJobObject(job,9,out current,(uint)Marshal.SizeOf(typeof(ExtendedLimits)),IntPtr.Zero))peak=Math.Max(peak,current.PeakJobMemory.ToUInt64());
                rssPeak=Math.Max(rssPeak,Rss(job,processes));
                if(rssPeak>520093696){reason="MEMORY_LIMIT";code=24;TerminateJobObject(job,code);break;}
                diskPeak=Math.Max(diskPeak,DiskUsage(directory));
                if(diskPeak>536870912){reason="DISK_LIMIT";code=22;TerminateJobObject(job,code);break;}
                if(timer.ElapsedMilliseconds>=600000){reason="TIME_LIMIT";code=21;TerminateJobObject(job,code);break;}
                if(WaitForSingleObject(process.Process,50)==0){GetExitCodeProcess(process.Process,out code);break;}
            }
            WaitForSingleObject(process.Process,5000);
            ExtendedLimits final;
            if(QueryInformationJobObject(job,9,out final,(uint)Marshal.SizeOf(typeof(ExtendedLimits)),IntPtr.Zero))peak=Math.Max(peak,final.PeakJobMemory.ToUInt64());
            return code==0?0:20;
        }catch(Exception e){reason=e.Message;return 23;}
        finally{
            // Closing the only job handle kills surviving grandchildren too.
            if(job!=IntPtr.Zero)CloseHandle(job);
            if(process.Thread!=IntPtr.Zero)CloseHandle(process.Thread);
            if(process.Process!=IntPtr.Zero)CloseHandle(process.Process);
            Marshal.FreeHGlobal(processes);
            File.WriteAllText(Path.Combine(directory,"sandbox.tsv"),"reason\texitCode\tpeakJobMemory\tpeakRssBytes\tpeakDiskBytes\tpid\n"+reason+"\t"+code+"\t"+peak+"\t"+rssPeak+"\t"+diskPeak+"\t"+process.ProcessId+"\n",new UTF8Encoding(false));
        }
    }
}
