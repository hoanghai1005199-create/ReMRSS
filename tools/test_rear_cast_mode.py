#!/usr/bin/env python3
"""Virtual casting defaults on; explicit direct/virtual choices persist."""
from pathlib import Path
import os, subprocess, tempfile
ROOT = Path(__file__).resolve().parents[1]
STUBS = {
 'android/content/SharedPreferences.java': '''package android.content;public interface SharedPreferences {boolean getBoolean(String k,boolean v);Editor edit();interface Editor{Editor putBoolean(String k,boolean v);void apply();}}''',
 'android/content/Context.java': '''package android.content;import java.util.*;public class Context {public static final int MODE_PRIVATE=0;static final Map<String,Boolean> data=new HashMap<>();public SharedPreferences getSharedPreferences(String n,int m){return new SharedPreferences(){public boolean getBoolean(String k,boolean v){return data.getOrDefault(k,v);}public Editor edit(){return new Editor(){public Editor putBoolean(String k,boolean v){data.put(k,v);return this;}public void apply(){}};}};}}''',
 'android/os/Build.java': '''package android.os;public class Build{public static class VERSION{public static int SDK_INT=37;}}''',
 'top/zainzh/rearscreen/BuildConfig.java': '''package top.zainzh.rearscreen;public final class BuildConfig{public static final boolean LAB_DIAGNOSTICS=false;}''',
 'top/zainzh/rearscreen/lab/CastMode.java': '''package top.zainzh.rearscreen.lab;public enum CastMode{DIRECT,VIRTUAL}''',
 'top/zainzh/rearscreen/lab/LabCompatibilityOverrides.java': '''package top.zainzh.rearscreen.lab;public final class LabCompatibilityOverrides{public static CastMode resolveCastMode(LabCompatibilityOverrides o,CastMode a){return a;}}''',
 'top/zainzh/rearscreen/lab/LabCompatibilityOverridesRuntime.java': '''package top.zainzh.rearscreen.lab;import android.content.Context;public final class LabCompatibilityOverridesRuntime{public static LabCompatibilityOverrides current(Context c){return new LabCompatibilityOverrides();}}''',
 'ModeTest.java': '''package top.zainzh.rearscreen;import android.content.Context;public class ModeTest {
 static void eq(boolean a,boolean b){if(a!=b)throw new AssertionError(a+" != "+b);}
 public static void main(String[] args){Context c=new Context();eq(RearCastMode.useVirtual(c),true);
  RearCastMode.setVirtual(c,true);eq(RearCastMode.useVirtual(new Context()),true);
  RearCastMode.setVirtual(c,false);eq(RearCastMode.useVirtual(new Context()),false);
  System.out.println("PASS virtual default, saved direct choice and saved virtual choice");
 }}'''
}
jdk = Path(os.environ.get('JAVA_HOME', ROOT/'.local/toolchains/jdk21'))/'bin'
with tempfile.TemporaryDirectory() as tmp:
 files=[]
 for name, content in STUBS.items():
  p=Path(tmp)/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(content);files.append(str(p))
 subprocess.run([str(jdk/'javac'),'-d',tmp,*files,str(ROOT/'android/app/src/main/java/top/zainzh/rearscreen/RearCastMode.java')],check=True)
 subprocess.run([str(jdk/'java'),'-cp',tmp,'top.zainzh.rearscreen.ModeTest'],check=True)
