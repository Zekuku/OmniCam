#!/usr/bin/env python3
"""Reader/writer for /odm/etc/camera/config/camera_unit_feature_config.protobuf.

Schema (taken from the .proto descriptor embedded in the camera SDK):

  FeatureTable { repeated string str_pool = 1; CameraFeatureTable camera_feature_table = 2;
                 CameraGroupFeatureTable camera_group_feature_table = 3; string version = 4; }
  CameraFeatureTable { map<string mode, ModeFeatureTable> mode_feature_tables = 1; }
  ModeFeatureTable   { map<int32 camera_type, CameraTypeFeatureTable> camera_type_feature_tables = 1; }
  CameraTypeFeatureTable { repeated Feature feature_list = 1; }
  Feature { feature_name_index=1; feature_key_name_index=2; feature_value_range_index=3;
            feature_default_Value_index=4; entry_type_index=5; feature_value_type_index=6;
            group_conflict=7; conflict_map=8; }

Every index points into str_pool, so never insert a string in the middle of the pool: append it
instead, otherwise all references shift and the camera dies in Value.initValue.

Helpers: load(path) -> {top, pool, f2, f3, version}; map_entries(blob) -> [(key, value)];
parse/ser round-trip byte-identically.
"""
"""Parser/writer for camera_unit_feature_config.protobuf.

FeatureTable { repeated string str_pool = 1; CameraFeatureTable camera_feature_table = 2;
               CameraGroupFeatureTable camera_group_feature_table = 3; string version = 4; }
CameraFeatureTable { map<string, ModeFeatureTable> mode_feature_tables = 1; }
ModeFeatureTable { map<int32, CameraTypeFeatureTable> camera_type_feature_tables = 1; }
CameraTypeFeatureTable { repeated Feature feature_list = 1; }
Feature { int32 feature_name_index=1; feature_key_name_index=2; feature_value_range_index=3;
          feature_default_Value_index=4; entry_type_index=5; feature_value_type_index=6;
          bool group_conflict=7; map<int32, ConflicFeatureList> conflict_map=8; }
"""
import struct

def rv(b,i):
    r=0;s=0
    while True:
        x=b[i]; i+=1; r|=(x&0x7f)<<s; s+=7
        if not x&0x80: return r,i

def enc(n):
    out=bytearray()
    while True:
        x=n&0x7f; n>>=7
        if n: out.append(x|0x80)
        else: out.append(x); break
    return bytes(out)

def parse(buf):
    out=[];i=0
    while i<len(buf):
        start=i
        key,i=rv(buf,i)
        fn=key>>3; wt=key&7
        if wt==2:
            ln,i=rv(buf,i); vs=i; ve=i+ln; i=ve
            out.append({'fn':fn,'wt':wt,'val':buf[vs:ve],'start':start,'vs':vs,'ve':ve})
        elif wt==0:
            v,j=rv(buf,i); out.append({'fn':fn,'wt':wt,'val':buf[i:j],'start':start,'vs':i,'ve':j}); i=j
        elif wt==1:
            out.append({'fn':fn,'wt':wt,'val':buf[i:i+8],'start':start,'vs':i,'ve':i+8}); i+=8
        elif wt==5:
            out.append({'fn':fn,'wt':wt,'val':buf[i:i+4],'start':start,'vs':i,'ve':i+4}); i+=4
        else:
            raise ValueError(f"wire {wt} at {start}")
    return out

def ser(entries):
    out=bytearray()
    for e in entries:
        out+=enc((e['fn']<<3)|e['wt'])
        if e['wt']==2: out+=enc(len(e['val']))
        out+=e['val']
    return bytes(out)

def varint_value(e):
    # e['val'] holds the raw varint bytes; decode base-128, do NOT read them big-endian
    # (that silently turns "130" = 82 01 into 33281 and wrecks every index >= 128).
    return rv(e['val'], 0)[0]

def load(path):
    data=open(path,'rb').read()
    top=parse(data)
    pool=[e['val'].decode('utf-8','replace') for e in top if e['fn']==1]
    f2=next((e['val'] for e in top if e['fn']==2), None)
    f3=next((e['val'] for e in top if e['fn']==3), None)
    f4=next((e['val'].decode() for e in top if e['fn']==4), '')
    return {'top':top,'pool':pool,'f2':f2,'f3':f3,'version':f4}

def map_entries(blob):
    """[{key: bytes|int, value: bytes}] for a protobuf map<> message."""
    out=[]
    for e in parse(blob):
        if e['wt']!=2: continue
        sub=parse(e['val'])
        k=v=None
        for s in sub:
            if s['fn']==1: k=s['val'] if s['wt']==2 else varint_value(s)
            elif s['fn']==2: v=s['val']
        out.append((k,v))
    return out
