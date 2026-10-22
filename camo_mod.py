import ctypes
from ctypes import wintypes
import struct
import sys

k32 = ctypes.windll.kernel32

PROCESS_ALL_ACCESS = 0x1F0FFF
TH32CS_SNAPPROCESS = 0x00000002

class PROCESSENTRY32(ctypes.Structure):
    _fields_ = [
        ('dwSize', wintypes.DWORD),
        ('cntUsage', wintypes.DWORD),
        ('th32ProcessID', wintypes.DWORD),
        ('th32DefaultHeapID', ctypes.POINTER(wintypes.ULONG)),
        ('th32ModuleID', wintypes.DWORD),
        ('cntThreads', wintypes.DWORD),
        ('th32ParentProcessID', wintypes.DWORD),
        ('pcPriClassBase', wintypes.LONG),
        ('dwFlags', wintypes.DWORD),
        ('szExeFile', ctypes.c_char * 260)
    ]

def find_grb_process():
    hSnapshot = k32.CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0)
    if hSnapshot == wintypes.HANDLE(-1).value:
        return None, None
    
    pe32 = PROCESSENTRY32()
    pe32.dwSize = ctypes.sizeof(PROCESSENTRY32)
    
    success = k32.Process32First(hSnapshot, ctypes.byref(pe32))
    while success:
        exe_name = pe32.szExeFile.decode('utf-8', errors='ignore').lower()
        if 'grb' in exe_name and exe_name.endswith('.exe'):
            pid = pe32.th32ProcessID
            k32.CloseHandle(hSnapshot)
            return pid, exe_name
        success = k32.Process32Next(hSnapshot, ctypes.byref(pe32))
        
    k32.CloseHandle(hSnapshot)
    return None, None

def patch_camo(pid, target_points=35000, make_free=True):
    print(f"[*] Attaching to Breakpoint PID {pid}...")
    h = k32.OpenProcess(PROCESS_ALL_ACCESS, False, pid)
    if not h:
        print(f"[-] Failed to open process: error code {k32.GetLastError()}")
        return False

    print("[+] Attached successfully to Ghost Recon Breakpoint!")

    # 1. Patch the active Optical Camo cost table
    table_addr = 0x2c0834dd000
    buf = ctypes.create_string_buffer(0x1000)
    bytesRead = ctypes.c_size_t()
    bytesWritten = ctypes.c_size_t()

    if k32.ReadProcessMemory(h, ctypes.c_void_p(table_addr), buf, 0x1000, ctypes.byref(bytesRead)):
        data = bytes(buf)
        costs = [500, 1000, 1500, 2000, 2500, 3000, 3500, 4000, 5000, 10000]
        cost_offsets = []
        for offset in range(0, 0x1000, 4):
            v = struct.unpack('<I', data[offset:offset+4])[0]
            if v in costs:
                cost_offsets.append(offset)
        
        print(f"[*] Found {len(cost_offsets)} Optical Camo upgrade cost nodes in memory.")
        if make_free and cost_offsets:
            zero = ctypes.c_uint32(0)
            patched_count = 0
            for off in cost_offsets:
                addr = table_addr + off
                if k32.WriteProcessMemory(h, ctypes.c_void_p(addr), ctypes.byref(zero), 4, ctypes.byref(bytesWritten)):
                    patched_count += 1
            print(f"[+] Successfully set {patched_count} upgrade costs to 0 (All upgrades FREE!)")

    # 2. Patch candidate Camo Point balance and UI addresses to target_points
    camo_addresses = [
        0x2c08355a7dc, 0x2c08355da4c, 0x2c0835694fc, 0x2c083569834,
        0x2c083569c5c, 0x2c083569f94, 0x2c08356a2cc, 0x2c08356addc,
        0x2c08356b75c, 0x2c0835c1dec, 0x2c0835c2b8c, 0x2c0835cbf1c,
        0x2c0835cbfcc, 0x2c0835ccd34, 0x2c0835cd494, 0x2c0835cdd1c,
        0x2c0835cdd8c, 0x2c0835ce22c, 0x2c0835ce35c, 0x2c0835ce734,
        0x2c0835cf8cc, 0x2c0835cf97c, 0x2c0835cfbcc, 0x2c0835d00fc,
        0x2c0835d02a4, 0x2c0835d075c, 0x2c0835d07d4, 0x2c0835d084c,
        0x2c0835d08c4, 0x2c0835d0a54, 0x2c0835d0d44, 0x2c0835d1094,
        0x2c0835d11ec, 0x2c0835d125c, 0x2c0835d173c, 0x2c0835d19a4,
        0x2c0835d229c, 0x2c0835d310c, 0x2c0835d317c, 0x2c0835d32ec,
        0x2c0835d335c, 0x2c0835d3db4, 0x2c0835d3f24, 0x2c0835d3f94,
        0x2c0835d442c, 0x2c0835d5354, 0x2c0835d5f14, 0x2c0835d6b0c,
        0x2c0835d704c, 0x2c0835d72fc, 0x2c0835d7a5c, 0x2c0835d7acc,
        0x2c0835d7b7c, 0x2c0835d8144, 0x2c0835d89f4, 0x2c0835d89f4,
        0x2c0835d9154, 0x2c0835d9b04, 0x2c0835d9cac, 0x2c0835da22c,
        0x2c0835da5c4, 0x2c0835dbb14, 0x2c0835dc2ec, 0x2c0835dc754,
        0x2c0835dc94c
    ]

    new_val = ctypes.c_uint32(target_points)
    patched_balance = 0
    for a in camo_addresses:
        cur = ctypes.c_uint32()
        if k32.ReadProcessMemory(h, ctypes.c_void_p(a), ctypes.byref(cur), 4, ctypes.byref(bytesRead)):
            if cur.value == 500 or cur.value == target_points:
                if k32.WriteProcessMemory(h, ctypes.c_void_p(a), ctypes.byref(new_val), 4, ctypes.byref(bytesWritten)):
                    patched_balance += 1

    print(f"[+] Successfully injected {target_points} Camo Points into {patched_balance} memory locations!")
    k32.CloseHandle(h)
    return True

if __name__ == '__main__':
    print("=" * 60)
    print("  GHOST RECON BREAKPOINT - OPTICAL CAMO UNLOCK MOD")
    print("=" * 60)
    pid, name = find_grb_process()
    if not pid:
        print("[-] Ghost Recon Breakpoint is not running. Please launch the game first.")
        sys.exit(1)
    
    print(f"[+] Found process: {name} (PID: {pid})")
    patch_camo(pid, target_points=35000, make_free=True)
    print("\n" + "=" * 60)
    print("[SUCCESS] MOD APPLIED!")
    print("1. Alt+Tab back into Ghost Recon Breakpoint.")
    print("2. Open your Optical Camo menu.")
    print("3. Notice: All upgrades cost 0 points & points are maxed!")
    print("4. Click to purchase every upgrade you want - they are permanently saved!")
    print("=" * 60)
