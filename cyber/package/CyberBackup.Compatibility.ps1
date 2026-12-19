# Compatibility helpers for Windows PowerShell 5.1 (.NET Framework) and PowerShell 7.
# The AES implementation uses Windows CNG AES-GCM so the on-disk format is identical.
if (-not ("GameDeskCyberCryptoCompat" -as [type])) {
$source = @'
using System;
using System.IO;
using System.Net.Security;
using System.Security.Cryptography.X509Certificates;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
public static class GameDeskCyberCryptoCompat {
 public static string ExpectedCertificateThumbprint { get; set; }
 public static bool ValidateServerCertificate(object sender,X509Certificate certificate,X509Chain chain,SslPolicyErrors errors){string expected=ExpectedCertificateThumbprint;return certificate!=null&&!String.IsNullOrWhiteSpace(expected)&&String.Equals(certificate.GetCertHashString(),expected,StringComparison.OrdinalIgnoreCase);}
 [StructLayout(LayoutKind.Sequential)] private struct AuthInfo { public int cbSize,dwInfoVersion; public IntPtr pbNonce; public int cbNonce; public IntPtr pbAuthData; public int cbAuthData; public IntPtr pbTag; public int cbTag; public IntPtr pbMacContext; public int cbMacContext,cbAAD; public long cbData; public int dwFlags; }
 [DllImport("bcrypt.dll",CharSet=CharSet.Unicode)] private static extern int BCryptOpenAlgorithmProvider(out IntPtr h,string id,string impl,int flags);
 [DllImport("bcrypt.dll",CharSet=CharSet.Unicode)] private static extern int BCryptSetProperty(IntPtr h,string p,byte[] b,int n,int flags);
 [DllImport("bcrypt.dll",CharSet=CharSet.Unicode)] private static extern int BCryptGetProperty(IntPtr h,string p,[Out] byte[] b,int n,out int got,int flags);
 [DllImport("bcrypt.dll")] private static extern int BCryptGenerateSymmetricKey(IntPtr h,out IntPtr k,[In,Out] byte[] obj,int objLen,byte[] secret,int secretLen,int flags);
 [DllImport("bcrypt.dll")] private static extern int BCryptEncrypt(IntPtr k,byte[] input,int inputLen,ref AuthInfo info,IntPtr padding,int paddingLen,[Out] byte[] output,int outputLen,out int written,int flags);
 [DllImport("bcrypt.dll")] private static extern int BCryptDecrypt(IntPtr k,byte[] input,int inputLen,ref AuthInfo info,IntPtr padding,int paddingLen,[Out] byte[] output,int outputLen,out int written,int flags);
 [DllImport("bcrypt.dll")] private static extern int BCryptDestroyKey(IntPtr k);
 [DllImport("bcrypt.dll")] private static extern int BCryptCloseAlgorithmProvider(IntPtr h,int flags);
 private static void Check(int s,string op){if(s!=0)throw new CryptographicException(op+" failed (NTSTATUS 0x"+s.ToString("X8")+").");}
 public static byte[] RandomBytes(int n){byte[] b=new byte[n];using(RandomNumberGenerator r=RandomNumberGenerator.Create())r.GetBytes(b);return b;}
 public static bool FixedTimeEquals(byte[] a,byte[] b){if(a==null||b==null||a.Length!=b.Length)return false;int d=0;for(int i=0;i<a.Length;i++)d|=a[i]^b[i];return d==0;}
 public static byte[] Pbkdf2Sha256(byte[] password,byte[] salt,int iterations,int length){
  if(iterations<1||length<1)throw new ArgumentOutOfRangeException();byte[] output=new byte[length],input=new byte[salt.Length+4],u=null,t=null;Buffer.BlockCopy(salt,0,input,0,salt.Length);
  try{using(HMACSHA256 h=new HMACSHA256(password)){int offset=0;uint block=1;while(offset<length){int p=input.Length-4;input[p]=(byte)(block>>24);input[p+1]=(byte)(block>>16);input[p+2]=(byte)(block>>8);input[p+3]=(byte)block;u=h.ComputeHash(input);t=(byte[])u.Clone();for(int j=1;j<iterations;j++){byte[] next=h.ComputeHash(u);Array.Clear(u,0,u.Length);u=next;for(int k=0;k<t.Length;k++)t[k]^=u[k];}int take=Math.Min(t.Length,length-offset);Buffer.BlockCopy(t,0,output,offset,take);offset+=take;block++;Array.Clear(u,0,u.Length);u=null;Array.Clear(t,0,t.Length);t=null;}}return output;}
  catch{Array.Clear(output,0,output.Length);throw;}finally{if(u!=null)Array.Clear(u,0,u.Length);if(t!=null)Array.Clear(t,0,t.Length);Array.Clear(input,0,input.Length);}
 }
 public static void ReadExactly(Stream s,byte[] b,int o,int n){int total=0;while(total<n){int r=s.Read(b,o+total,n-total);if(r<=0)throw new EndOfStreamException("Unexpected end of encrypted backup.");total+=r;}}
 public static bool IsPathWithin(string parentPath,string candidatePath){string p=Path.GetFullPath(parentPath).TrimEnd(Path.DirectorySeparatorChar,Path.AltDirectorySeparatorChar),c=Path.GetFullPath(candidatePath);if(String.Equals(p,c.TrimEnd(Path.DirectorySeparatorChar,Path.AltDirectorySeparatorChar),StringComparison.OrdinalIgnoreCase))return true;return c.StartsWith(p+Path.DirectorySeparatorChar,StringComparison.OrdinalIgnoreCase);}
 public static string GetRelativePath(string parentPath,string candidatePath){string p=Path.GetFullPath(parentPath).TrimEnd(Path.DirectorySeparatorChar,Path.AltDirectorySeparatorChar),c=Path.GetFullPath(candidatePath);if(String.Equals(p,c.TrimEnd(Path.DirectorySeparatorChar,Path.AltDirectorySeparatorChar),StringComparison.OrdinalIgnoreCase))return ".";if(!IsPathWithin(p,c))throw new IOException("The requested path is not below its expected root.");return c.Substring(p.Length+1);}
 public sealed class AesGcmCompat:IDisposable{
  private IntPtr algorithm,key;private byte[] keyObject;
  public AesGcmCompat(byte[] bytes){if(bytes==null||bytes.Length!=32)throw new CryptographicException("AES-256 requires a 32-byte key.");Check(BCryptOpenAlgorithmProvider(out algorithm,"AES",null,0),"Open AES");try{byte[] mode=Encoding.Unicode.GetBytes("ChainingModeGCM\0");Check(BCryptSetProperty(algorithm,"ChainingMode",mode,mode.Length,0),"Set AES-GCM mode");byte[] len=new byte[4];int got;Check(BCryptGetProperty(algorithm,"ObjectLength",len,4,out got,0),"Get key object length");keyObject=new byte[BitConverter.ToInt32(len,0)];Check(BCryptGenerateSymmetricKey(algorithm,out key,keyObject,keyObject.Length,bytes,bytes.Length,0),"Generate AES key");}catch{Dispose();throw;}}
  private void Transform(byte[] nonce,byte[] input,byte[] output,byte[] tag,byte[] aad,bool decrypt){if(nonce==null||nonce.Length!=12||tag==null||tag.Length!=16||input.Length!=output.Length)throw new CryptographicException("Invalid AES-GCM buffer length.");GCHandle n=default(GCHandle),a=default(GCHandle),t=default(GCHandle);byte[] inBuf=input.Length==0?new byte[1]:input,outBuf=output.Length==0?new byte[1]:output;try{n=GCHandle.Alloc(nonce,GCHandleType.Pinned);if(aad.Length>0)a=GCHandle.Alloc(aad,GCHandleType.Pinned);t=GCHandle.Alloc(tag,GCHandleType.Pinned);AuthInfo i=new AuthInfo();i.cbSize=Marshal.SizeOf(typeof(AuthInfo));i.dwInfoVersion=1;i.pbNonce=n.AddrOfPinnedObject();i.cbNonce=nonce.Length;i.pbAuthData=aad.Length==0?IntPtr.Zero:a.AddrOfPinnedObject();i.cbAuthData=aad.Length;i.pbTag=t.AddrOfPinnedObject();i.cbTag=tag.Length;int written;int status=decrypt?BCryptDecrypt(key,inBuf,input.Length,ref i,IntPtr.Zero,0,outBuf,output.Length,out written,0):BCryptEncrypt(key,inBuf,input.Length,ref i,IntPtr.Zero,0,outBuf,output.Length,out written,0);Check(status,decrypt?"AES-GCM authentication/decryption":"AES-GCM encryption");if(written!=input.Length)throw new CryptographicException("Unexpected AES-GCM output length.");}finally{if(n.IsAllocated)n.Free();if(a.IsAllocated)a.Free();if(t.IsAllocated)t.Free();if(input.Length==0)Array.Clear(inBuf,0,inBuf.Length);if(output.Length==0)Array.Clear(outBuf,0,outBuf.Length);}}
  public void Encrypt(byte[] n,byte[] p,byte[] c,byte[] tag,byte[] aad){Transform(n,p,c,tag,aad,false);}
  public void Decrypt(byte[] n,byte[] c,byte[] tag,byte[] p,byte[] aad){Transform(n,c,p,tag,aad,true);}
  public void Dispose(){if(key!=IntPtr.Zero){BCryptDestroyKey(key);key=IntPtr.Zero;}if(algorithm!=IntPtr.Zero){BCryptCloseAlgorithmProvider(algorithm,0);algorithm=IntPtr.Zero;}if(keyObject!=null){Array.Clear(keyObject,0,keyObject.Length);keyObject=null;}}
 }
}
'@
Add-Type -TypeDefinition $source -Language CSharp
}
function New-CyberBackupRandomBytes { param([int]$Count) return ,([GameDeskCyberCryptoCompat]::RandomBytes($Count)) }
function Read-CyberBackupExactly { param([IO.Stream]$Stream,[byte[]]$Buffer,[int]$Offset,[int]$Count) [GameDeskCyberCryptoCompat]::ReadExactly($Stream,$Buffer,$Offset,$Count) }
