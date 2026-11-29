# Shrink unused library code and resources, but keep all of the app's own classes
# and names exactly as they are (enum names are stored in the database and backups).
-dontobfuscate
-keep class com.mysoftwares.todo.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
