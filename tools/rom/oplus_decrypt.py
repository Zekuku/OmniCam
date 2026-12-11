#!/usr/bin/env python3
"""Offline decryptor for OPPO/realme *encrypted camera configs*.

Those files (`oplus_camera_preview_decision_config.json`,
`oplus_camera_algo_switch_config`, ...) are wrapped by
`libAlgoProcess!apsDecryptBuff`, which really just dlopen()s
`libOplusSecurity.so` and calls `decode(buf+4, len-8, 1)`.
This script emulates that AArch64 `decode()` with unicorn on x86, so the
plaintext can be recovered without the phone.

Usage:
  python3 tools/rom/oplus_decrypt.py <libOplusSecurity.so> <encrypted> <out.bin> [0x1280] [1]

Example:
  python3 tools/rom/oplus_decrypt.py \
      artifacts/x10pro/rom/odm/lib64/libOplusSecurity.so \
      artifacts/x10pro/rom/config/oplus_camera_preview_decision_config.json \
      /tmp/decision.plain.json

Requires: pip install --user unicorn
"""
import sys
from unicorn import *
from unicorn.arm64_const import *

def align(x,n=16): return (x+n-1)//n*n

class Emu:
    def __init__(self, path, trace=False):
        self.trace=trace
        self.uc = Uc(UC_ARCH_ARM64, UC_MODE_ARM)
        data=open(path,'rb').read()
        self.uc.mem_map(0, 0x10000)
        self.uc.mem_write(0, data[:0x10000] + b"\0"*(0x10000-len(data[:0x10000])))
        self.uc.mem_map(0x100000, 0x100000)            # stack
        self.uc.reg_write(UC_ARM64_REG_SP, 0x100000+0x80000)
        self.heap_base=0x200000; self.heap=self.heap_base
        self.uc.mem_map(self.heap_base, 0x600000)      # heap
        self.uc.mem_map(0x1000000, 0x200000)           # input
        self.sentinel=0x2000000
        self.uc.mem_map(self.sentinel, 0x1000)
        self.done=False; self.retval=None
        self._hook_plt(); self._hook_sentinel()
        self.uc.hook_add(UC_HOOK_MEM_INVALID, self._mem_invalid)
        self.uc.hook_add(UC_HOOK_INSN_INVALID, self._insn_invalid)

    def _mem_invalid(self, uc, access, address, size, value, user):
        print("MEM_INVALID", access, hex(address), size, "pc", hex(uc.reg_read(UC_ARM64_REG_PC)))
        return False
    def _insn_invalid(self, uc, user):
        print("INSN_INVALID pc", hex(uc.reg_read(UC_ARM64_REG_PC)))
        return False
    def _ret(self):
        self.uc.reg_write(UC_ARM64_REG_PC, self.uc.reg_read(UC_ARM64_REG_LR))

    def _hook_plt(self):
        PLT0=0x1e80
        syms=["__cxa_finalize","__cxa_atexit","__register_atfork","strlen","malloc","fprintf","free","fwrite","memset"]
        for i,name in enumerate(syms):
            self.uc.hook_add(UC_HOOK_CODE, self._mk_plt(name), begin=PLT0+0x20+i*16, end=PLT0+0x20+i*16)

    def _mk_plt(self,name):
        def h(uc,address,size,user):
            a=uc.reg_read(UC_ARM64_REG_X0); b=uc.reg_read(UC_ARM64_REG_X1); c=uc.reg_read(UC_ARM64_REG_X2)
            if self.trace: print("PLT",name,hex(a),hex(b),hex(c),"lr",hex(uc.reg_read(UC_ARM64_REG_LR)))
            if name=="malloc":
                n=a
                p=align(self.heap); self.heap=p+n+16
                uc.reg_write(UC_ARM64_REG_X0,p)
                uc.mem_write(p, b"\0"*n)
            elif name=="strlen":
                p=a; s=0
                while uc.mem_read(p+s,1)!=b"\0": s+=1
                uc.reg_write(UC_ARM64_REG_X0,s)
            elif name=="memset":
                n=c
                if n>0x400000: 
                    print("WARN memset huge",hex(a),b,hex(n)); n=0
                uc.mem_write(a, bytes([b&0xff])*n)
                uc.reg_write(UC_ARM64_REG_X0,a)
            elif name=="fwrite":
                uc.reg_write(UC_ARM64_REG_X0,c)
            else:
                uc.reg_write(UC_ARM64_REG_X0,0)
            self._ret()
        return h

    def _hook_sentinel(self):
        def h(uc,address,size,user):
            self.done=True; self.retval=uc.reg_read(UC_ARM64_REG_X0); uc.emu_stop()
        self.uc.hook_add(UC_HOOK_CODE,h,begin=self.sentinel,end=self.sentinel)

    def call(self, addr, args):
        for i,a in enumerate(args):
            self.uc.reg_write(UC_ARM64_REG_X0+i, a & 0xffffffffffffffff)
        self.uc.reg_write(UC_ARM64_REG_LR, self.sentinel)
        try:
            self.uc.emu_start(addr, self.sentinel, count=500_000_000)
        except UcError as ex:
            print("UC ERROR", ex, "pc", hex(self.uc.reg_read(UC_ARM64_REG_PC)))
        print("final pc", hex(self.uc.reg_read(UC_ARM64_REG_PC)), "x30", hex(self.uc.reg_read(UC_ARM64_REG_LR)))
        if self.retval is None:
            self.retval=self.uc.reg_read(UC_ARM64_REG_X0)
        return self.retval

def main():
    so, src, out = sys.argv[1], sys.argv[2], sys.argv[3]
    func = int(sys.argv[4],16) if len(sys.argv)>4 else 0x1280
    mode = int(sys.argv[5]) if len(sys.argv)>5 else 1
    raw=open(src,'rb').read()
    if "--raw" in sys.argv:
        blob=raw
    else:
        blob=raw[4:-4]
    print("input len",len(blob),"first bytes",blob[:8].hex(),"last",blob[-4:].hex())
    e=Emu(so, trace=("--trace" in sys.argv))
    ptr=0x1000000
    e.uc.mem_write(ptr, blob)
    r=e.call(func,[ptr,len(blob),mode])
    print("ret", hex(r) if r is not None else None, "done",e.done)
    if r:
        mem=bytes(e.uc.mem_read(r, 256))
        print("head:",mem[:120])
        # copy 4MB max
        data=bytes(e.uc.mem_read(r, 4*1024*1024))
        end=data.find(b"\0\0\0")
        open(out,'wb').write(data)
        print("wrote",out)

if __name__=="__main__":
    main()
