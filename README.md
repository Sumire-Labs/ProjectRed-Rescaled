# ProjectRed Rescaled

This mod is still in development and is probably unstable.

A rewrite of [ProjectRed](https://github.com/MrTJP/ProjectRed) by MrTJP, ChickenBones and covers1624 for
Cleanroom / Java 25 / Scala 3.

## Description

This is not just a rewrite for Cleanroom / Java 25 / Scala 3.
Like the original 1.12.2 version, it is still written in Scala. On top of that, as many of the new features from
ProjectRed 1.21.1 as possible have been backported in a form that fits 1.12.2, and machine behavior and more have been
replaced with the 1.21.1 versions.

When migrating from the original ProjectRed, always take all items out of ProjectRed pipes and machines and store them
in chests first.

Unlike the original, this is not a modular mod: all of the modules below are combined into one jar.

- Core
- Transmission
- Integration
- Fabrication
- Illumination
- Expansion
- Transportation
- Relocation
- Exploration
- Compatibility

## Dependencies

### Required

- [Cleanroom](https://github.com/CleanroomMC/Cleanroom) 0.7.14-alpha or newer (Java 25)
- [Scalar](https://github.com/CleanroomMC/Scalar) 3.10.0 or newer
- [MrTJPCore Rescaled](https://github.com/Sumire-Labs/MrTJPCore-Rescaled) 3.1.0-beta or newer
- [CBMultipart Rescaled](https://github.com/Sumire-Labs/CBMultipart-Rescaled) 3.3.0-beta or newer
- [CodeChicken Lib CRE](https://github.com/Refitbench/CodeChickenLib) 3.3.10 or newer

### Optional

- [Had Enough Items](https://github.com/CleanroomMC/HadEnoughItems)
- [OpenComputers by kappa-maintainer](https://github.com/kappa-maintainer/OpenComputers): computers read bundled cable
  input, and the Screwdriver works as a wrench
- Chisel: ProjectRed marble and basalt join Chisel's marble and basalt groups
- TreeCapitator: the gem axes fell whole trees

## Credits

- **MrTJP, ChickenBones, covers1624 and contributors**: authors of [ProjectRed](https://github.com/MrTJP/ProjectRed).
  The backported features and textures come from its 1.21.1 branch.
- **Eloraam**: author of RedPower 2, which ProjectRed carries on.
- [kappa-maintainer/ProjectRed](https://github.com/kappa-maintainer/ProjectRed): the first Cleanroom / Scala 3 port,
  used as a reference for this fork.
- [GTNewHorizons/ProjectRed](https://github.com/GTNewHorizons/ProjectRed): bug fixes adopted in this fork.

## License

[MIT](LICENSE.md), the same as the original mod. The build template's license notice is kept in
[gradle/TEMPLATE-LICENSE.md](gradle/TEMPLATE-LICENSE.md).
