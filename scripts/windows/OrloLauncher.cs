using System;
using System.Collections;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Windows.Forms;

[assembly: AssemblyTitle("Volta")]
[assembly: AssemblyProduct("Volta")]
[assembly: AssemblyDescription("Volta browser preview")]

internal static class OrloLauncher
{
    [STAThread]
    private static int Main()
    {
        try
        {
            string local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            if (String.IsNullOrWhiteSpace(local) || !Path.IsPathRooted(local))
                throw new IOException("Windows could not locate your local app data folder.");
            string profile = Path.Combine(local, "Orlo");
            DirectoryInfo directory = Directory.CreateDirectory(profile);
            if ((directory.Attributes & FileAttributes.ReparsePoint) != 0)
                throw new IOException("The Volta profile folder must not be a junction or symbolic link.");

            string runtime = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "runtime");
            var launch = new ProcessStartInfo(Path.Combine(runtime, "Ardia.exe"));
            launch.UseShellExecute = false;
            launch.WorkingDirectory = runtime;
            var inherited = new ArrayList(launch.EnvironmentVariables.Keys);
            foreach (string key in inherited)
            {
                if (key.StartsWith("ARDIA_", StringComparison.OrdinalIgnoreCase) ||
                    key.Equals("SSLKEYLOGFILE", StringComparison.OrdinalIgnoreCase))
                    launch.EnvironmentVariables.Remove(key);
            }
            launch.EnvironmentVariables["ARDIA_DATA_DIR"] = profile;
            using (Process child = Process.Start(launch))
            {
                if (child == null) throw new IOException("Windows did not start the browser.");
            }
            return 0;
        }
        catch (Exception error)
        {
            MessageBox.Show(error.Message, "Volta could not start", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }
}
