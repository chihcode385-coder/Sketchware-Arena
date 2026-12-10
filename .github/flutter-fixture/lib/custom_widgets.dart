import 'package:flutter/material.dart';

/// Custom widgets used by the Widgets creator of the harness.
class GradientButton extends StatelessWidget {
  const GradientButton({super.key, required this.label, this.onPressed, this.color});

  final String label;
  final VoidCallback? onPressed;
  final Color? color;

  @override
  Widget build(BuildContext context) {
    final c = color ?? Colors.indigo;
    return InkWell(
      onTap: onPressed,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 12),
        decoration: BoxDecoration(borderRadius: BorderRadius.circular(24), gradient: LinearGradient(colors: [c, c.withValues(alpha: 0.6)])),
        child: Text(label, style: const TextStyle(color: Colors.white)),
      ),
    );
  }
}

class RoundedBox extends StatelessWidget {
  const RoundedBox({super.key, this.children = const [], this.radius = 12});

  final List<Widget> children;
  final double radius;

  @override
  Widget build(BuildContext context) => Container(
        padding: const EdgeInsets.all(8),
        decoration: BoxDecoration(border: Border.all(color: Colors.grey), borderRadius: BorderRadius.circular(radius)),
        child: Column(mainAxisSize: MainAxisSize.min, children: children),
      );
}
